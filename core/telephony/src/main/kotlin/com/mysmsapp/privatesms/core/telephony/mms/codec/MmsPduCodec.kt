package com.mysmsapp.privatesms.core.telephony.mms.codec

import java.util.Locale

/**
 * Clean-room Kotlin encoder and bounded decoder for OMA MMS Encapsulation (`WAP-209`)
 * and WAP Wireless Session Protocol (`WAP-230`) multipart bodies.
 *
 * Written strictly from public OMA/WAP wire specifications as 100% first-party Kotlin code.
 */
object MmsPduCodec {
    // WAP-230 Appendix A Table 39 WSP Part Header Field Assignments (low 7 bits)
    private const val WSP_PART_HEADER_CONTENT_LOCATION: Int = 0x0E
    private const val WSP_PART_HEADER_CONTENT_DISPOSITION_LEGACY: Int = 0x2E
    private const val WSP_PART_HEADER_X_WAP_CONTENT_URI: Int = 0x30
    private const val WSP_PART_HEADER_CONTENT_ID: Int = 0x40
    private const val WSP_PART_HEADER_CONTENT_DISPOSITION: Int = 0x45

    private const val MAX_CAPTURED_EXTENSION_HEADERS: Int = 32

    /**
     * Serializes any supported [MmsPdu] into its canonical `WAP-209` binary wire representation.
     */
    fun encode(pdu: MmsPdu): ByteArray =
        when (pdu) {
            is SendReqPdu -> encodeSendReq(pdu)
            is SendConfPdu -> encodeSendConf(pdu)
            is NotificationIndPdu -> encodeNotificationInd(pdu)
            is NotifyRespIndPdu -> encodeNotifyRespInd(pdu)
            is RetrieveConfPdu -> encodeRetrieveConf(pdu)
            is AcknowledgeIndPdu -> encodeAcknowledgeInd(pdu)
            is DeliveryIndPdu -> encodeDeliveryInd(pdu)
        }

    /**
     * Safely decodes an untrusted MMS PDU byte array under strict [limits].
     * Never throws on malformed or hostile bytes; always returns [MmsDecodeResult.Success]
     * or [MmsDecodeResult.Rejected] with a PII-free diagnostic string.
     */
    fun decode(
        bytes: ByteArray,
        limits: MmsDecoderLimits = MmsDecoderLimits(),
    ): MmsDecodeResult {
        if (bytes.isEmpty()) {
            return MmsDecodeResult.Rejected(
                reason = MmsDecodeFailureReason.EMPTY_PAYLOAD,
                safeDiagnostic = "Empty MMS PDU byte array",
            )
        }
        if (bytes.size > limits.maxPduBytes) {
            return MmsDecodeResult.Rejected(
                reason = MmsDecodeFailureReason.PAYLOAD_EXCEEDS_MAX_BYTES,
                safeDiagnostic = "MMS PDU exceeds configured maxPduBytes cap",
            )
        }
        return try {
            decodeInternal(BoundedWspReader(buffer = bytes, limits = limits))
        } catch (e: MmsCodecException) {
            MmsDecodeResult.Rejected(
                reason = e.reason,
                safeDiagnostic = e.safeDiagnostic,
            )
        }
    }

    private fun encodeSendReq(pdu: SendReqPdu): ByteArray {
        require(pdu.transactionId.isNotBlank()) { "Send.req requires non-blank transactionId" }
        require(pdu.to.isNotEmpty() || pdu.cc.isNotEmpty() || pdu.bcc.isNotEmpty()) {
            "Send.req requires at least one recipient in to, cc, or bcc"
        }
        val writer = WspByteWriter(512)
        // Mandatory leading triplet per WAP-209 Section 6.1: Message-Type, Transaction-ID, MMS-Version
        writeHeaderOctet(writer, Wap209Headers.MESSAGE_TYPE, MmsMessageType.SEND_REQ.wireOctet)
        writeHeaderText(writer, Wap209Headers.TRANSACTION_ID, pdu.transactionId)
        writeHeaderShortInt(writer, Wap209Headers.MMS_VERSION, pdu.mmsVersion.shortIntValue)

        pdu.dateEpochSeconds?.let { writeHeaderLongInt(writer, Wap209Headers.DATE, it) }
        writeFromHeader(writer, pdu.from)
        pdu.to.forEach { writeHeaderEncodedText(writer, Wap209Headers.TO, it.toWireEncodedText()) }
        pdu.cc.forEach { writeHeaderEncodedText(writer, Wap209Headers.CC, it.toWireEncodedText()) }
        pdu.bcc.forEach { writeHeaderEncodedText(writer, Wap209Headers.BCC, it.toWireEncodedText()) }
        pdu.subject?.takeIf { it.text.isNotEmpty() }?.let {
            writeHeaderEncodedText(writer, Wap209Headers.SUBJECT, it)
        }
        writeHeaderOctet(writer, Wap209Headers.MESSAGE_CLASS, pdu.messageClass.wireOctet)
        writeTimeTokenHeader(
            writer = writer,
            headerField = Wap209Headers.EXPIRY,
            seconds = pdu.expirySeconds,
            isRelative = pdu.expiryIsRelative,
        )
        writeHeaderOctet(writer, Wap209Headers.PRIORITY, pdu.priority.wireOctet)
        writeHeaderBoolean(writer, Wap209Headers.DELIVERY_REPORT, pdu.deliveryReport)
        writeHeaderBoolean(writer, Wap209Headers.READ_REPORT, pdu.readReport)

        // Content-Type MUST be the final header before the WSP multipart body
        writer.writeOctet(Wap209Headers.CONTENT_TYPE)
        WspContentTypeCodec.encode(writer, pdu.contentType)
        encodeBody(writer, pdu.contentType, pdu.parts)
        return writer.toByteArray()
    }

    private fun encodeSendConf(pdu: SendConfPdu): ByteArray {
        require(pdu.transactionId.isNotBlank()) { "Send.conf requires non-blank transactionId" }
        val writer = WspByteWriter(128)
        writeHeaderOctet(writer, Wap209Headers.MESSAGE_TYPE, MmsMessageType.SEND_CONF.wireOctet)
        writeHeaderText(writer, Wap209Headers.TRANSACTION_ID, pdu.transactionId)
        writeHeaderShortInt(writer, Wap209Headers.MMS_VERSION, pdu.mmsVersion.shortIntValue)
        writeHeaderOctet(writer, Wap209Headers.RESPONSE_STATUS, pdu.responseStatus.wireOctet)
        pdu.messageId?.takeIf { it.isNotBlank() }?.let {
            writeHeaderText(writer, Wap209Headers.MESSAGE_ID, it)
        }
        pdu.responseText?.takeIf { it.text.isNotEmpty() }?.let {
            writeHeaderEncodedText(writer, Wap209Headers.RESPONSE_TEXT, it)
        }
        return writer.toByteArray()
    }

    private fun encodeNotificationInd(pdu: NotificationIndPdu): ByteArray {
        require(pdu.transactionId.isNotBlank()) { "Notification.ind requires non-blank transactionId" }
        require(pdu.contentLocation.isNotBlank()) { "Notification.ind requires non-blank contentLocation" }
        val writer = WspByteWriter(256)
        writeHeaderOctet(writer, Wap209Headers.MESSAGE_TYPE, MmsMessageType.NOTIFICATION_IND.wireOctet)
        writeHeaderText(writer, Wap209Headers.TRANSACTION_ID, pdu.transactionId)
        writeHeaderShortInt(writer, Wap209Headers.MMS_VERSION, pdu.mmsVersion.shortIntValue)
        pdu.from?.let { writeFromHeader(writer, it) }
        pdu.subject?.takeIf { it.text.isNotEmpty() }?.let {
            writeHeaderEncodedText(writer, Wap209Headers.SUBJECT, it)
        }
        pdu.dateEpochSeconds?.takeIf { it > 0L }?.let {
            writeHeaderLongInt(writer, Wap209Headers.DATE, it)
        }
        pdu.messageId?.takeIf { it.isNotBlank() }?.let {
            writeHeaderText(writer, Wap209Headers.MESSAGE_ID, it)
        }
        writeHeaderOctet(writer, Wap209Headers.MESSAGE_CLASS, pdu.messageClass.wireOctet)
        writeHeaderLongInt(writer, Wap209Headers.MESSAGE_SIZE, pdu.messageSizeBytes)
        writeTimeTokenHeader(
            writer = writer,
            headerField = Wap209Headers.EXPIRY,
            seconds = pdu.expirySeconds,
            isRelative = pdu.expiryIsRelative,
        )
        pdu.deliveryReport?.let { writeHeaderBoolean(writer, Wap209Headers.DELIVERY_REPORT, it) }
        writeHeaderText(writer, Wap209Headers.CONTENT_LOCATION, pdu.contentLocation)
        return writer.toByteArray()
    }

    private fun encodeNotifyRespInd(pdu: NotifyRespIndPdu): ByteArray {
        require(pdu.transactionId.isNotBlank()) { "NotifyResp.ind requires non-blank transactionId" }
        val writer = WspByteWriter(64)
        writeHeaderOctet(writer, Wap209Headers.MESSAGE_TYPE, MmsMessageType.NOTIFY_RESP_IND.wireOctet)
        writeHeaderText(writer, Wap209Headers.TRANSACTION_ID, pdu.transactionId)
        writeHeaderShortInt(writer, Wap209Headers.MMS_VERSION, pdu.mmsVersion.shortIntValue)
        writeHeaderOctet(writer, Wap209Headers.STATUS, pdu.status.wireOctet)
        pdu.reportAllowed?.let { writeHeaderBoolean(writer, Wap209Headers.REPORT_ALLOWED, it) }
        return writer.toByteArray()
    }

    private fun encodeRetrieveConf(pdu: RetrieveConfPdu): ByteArray {
        val writer = WspByteWriter(512)
        writeHeaderOctet(writer, Wap209Headers.MESSAGE_TYPE, MmsMessageType.RETRIEVE_CONF.wireOctet)
        pdu.transactionId?.takeIf { it.isNotBlank() }?.let {
            writeHeaderText(writer, Wap209Headers.TRANSACTION_ID, it)
        }
        writeHeaderShortInt(writer, Wap209Headers.MMS_VERSION, pdu.mmsVersion.shortIntValue)
        pdu.messageId?.takeIf { it.isNotBlank() }?.let {
            writeHeaderText(writer, Wap209Headers.MESSAGE_ID, it)
        }
        writeHeaderLongInt(writer, Wap209Headers.DATE, pdu.dateEpochSeconds)
        pdu.from?.let { writeFromHeader(writer, it) }
        pdu.to.forEach { writeHeaderEncodedText(writer, Wap209Headers.TO, it.toWireEncodedText()) }
        pdu.cc.forEach { writeHeaderEncodedText(writer, Wap209Headers.CC, it.toWireEncodedText()) }
        pdu.subject?.takeIf { it.text.isNotEmpty() }?.let {
            writeHeaderEncodedText(writer, Wap209Headers.SUBJECT, it)
        }
        writeHeaderOctet(writer, Wap209Headers.MESSAGE_CLASS, pdu.messageClass.wireOctet)
        writeHeaderOctet(writer, Wap209Headers.PRIORITY, pdu.priority.wireOctet)
        pdu.deliveryReport?.let { writeHeaderBoolean(writer, Wap209Headers.DELIVERY_REPORT, it) }
        pdu.readReport?.let { writeHeaderBoolean(writer, Wap209Headers.READ_REPORT, it) }
        if (pdu.retrieveStatus != MmsRetrieveStatus.OK || pdu.retrieveText != null) {
            writeHeaderOctet(writer, Wap209Headers.RETRIEVE_STATUS, pdu.retrieveStatus.wireOctet)
        }
        pdu.retrieveText?.takeIf { it.text.isNotEmpty() }?.let {
            writeHeaderEncodedText(writer, Wap209Headers.RETRIEVE_TEXT, it)
        }

        // Content-Type MUST be final header before body
        writer.writeOctet(Wap209Headers.CONTENT_TYPE)
        WspContentTypeCodec.encode(writer, pdu.contentType)
        encodeBody(writer, pdu.contentType, pdu.parts)
        return writer.toByteArray()
    }

    private fun encodeAcknowledgeInd(pdu: AcknowledgeIndPdu): ByteArray {
        require(pdu.transactionId.isNotBlank()) { "Acknowledge.ind requires non-blank transactionId" }
        val writer = WspByteWriter(64)
        writeHeaderOctet(writer, Wap209Headers.MESSAGE_TYPE, MmsMessageType.ACKNOWLEDGE_IND.wireOctet)
        writeHeaderText(writer, Wap209Headers.TRANSACTION_ID, pdu.transactionId)
        writeHeaderShortInt(writer, Wap209Headers.MMS_VERSION, pdu.mmsVersion.shortIntValue)
        pdu.reportAllowed?.let { writeHeaderBoolean(writer, Wap209Headers.REPORT_ALLOWED, it) }
        return writer.toByteArray()
    }

    private fun encodeDeliveryInd(pdu: DeliveryIndPdu): ByteArray {
        require(pdu.messageId.isNotBlank()) { "Delivery.ind requires non-blank messageId" }
        require(pdu.to.isNotEmpty()) { "Delivery.ind requires at least one To address" }
        val writer = WspByteWriter(128)
        writeHeaderOctet(writer, Wap209Headers.MESSAGE_TYPE, MmsMessageType.DELIVERY_IND.wireOctet)
        writeHeaderShortInt(writer, Wap209Headers.MMS_VERSION, pdu.mmsVersion.shortIntValue)
        writeHeaderText(writer, Wap209Headers.MESSAGE_ID, pdu.messageId)
        pdu.to.forEach { writeHeaderEncodedText(writer, Wap209Headers.TO, it.toWireEncodedText()) }
        writeHeaderLongInt(writer, Wap209Headers.DATE, pdu.dateEpochSeconds)
        writeHeaderOctet(writer, Wap209Headers.STATUS, pdu.status.wireOctet)
        return writer.toByteArray()
    }

    private fun encodeBody(
        writer: WspByteWriter,
        envelopeContentType: WspContentType,
        parts: List<MmsPart>,
    ) {
        val isMultipart = envelopeContentType.normalizedMimeType.startsWith("application/vnd.wap.multipart.")
        if (!isMultipart) {
            parts.firstOrNull()?.let { writer.writeBytes(it.payload) }
            return
        }
        writer.writeUintvar(parts.size)
        for (part in parts) {
            val partHeaders = WspByteWriter(96)
            WspContentTypeCodec.encode(
                writer = partHeaders,
                contentType =
                    WspContentType(
                        mimeType = part.contentType,
                        charsetMibEnum = part.charsetMibEnum,
                        nameParam = part.name,
                        filenameParam = part.filename,
                    ),
            )
            part.contentLocation?.takeIf { it.isNotBlank() }?.let { loc ->
                partHeaders.writeShortInteger(WSP_PART_HEADER_CONTENT_LOCATION)
                partHeaders.writeTextString(loc)
            }
            part.contentId?.takeIf { it.isNotBlank() }?.let { cid ->
                partHeaders.writeShortInteger(WSP_PART_HEADER_CONTENT_ID)
                partHeaders.writeQuotedString(cid)
            }
            part.contentDisposition?.takeIf { it.isNotBlank() }?.let { disp ->
                partHeaders.writeShortInteger(WSP_PART_HEADER_CONTENT_DISPOSITION)
                partHeaders.writeTextString(disp)
            }
            for ((extName, extValue) in part.carrierExtensionHeaders) {
                if (extName.isNotBlank()) {
                    partHeaders.writeTokenText(extName)
                    partHeaders.writeTextString(extValue)
                }
            }

            val headerBytes = partHeaders.toByteArray()
            writer.writeUintvar(headerBytes.size)
            writer.writeUintvar(part.payload.size)
            writer.writeBytes(headerBytes)
            writer.writeBytes(part.payload)
        }
    }

    private fun decodeInternal(reader: BoundedWspReader): MmsDecodeResult {
        val acc = ParsedHeaders()
        val warnings = LinkedHashSet<MmsDecodeWarning>()

        while (reader.hasRemaining && acc.contentType == null) {
            if (reader.bytesReadFromSlice > reader.limits.maxHeaderBytes) {
                throw MmsCodecException(
                    MmsDecodeFailureReason.HEADER_EXCEEDS_MAX_BYTES,
                    "MMS header section exceeded maxHeaderBytes cap",
                )
            }

            val lead = reader.peekUnsignedByte()
            if ((lead and 0x80) == 0) {
                // Textual Application-header (Token-text + Text-string) inserted by carrier MMSC
                if (lead < 0x20) {
                    throw MmsCodecException(
                        MmsDecodeFailureReason.CORRUPT_HEADER_VALUE,
                        "Invalid control octet in MMS header field name",
                    )
                }
                val headerName = reader.readNullTerminatedAscii().trim()
                val headerVal = reader.readNullTerminatedAscii(stripDoubleQuote = true)
                if (headerName.isNotEmpty() && acc.carrierExtensions.size < MAX_CAPTURED_EXTENSION_HEADERS) {
                    acc.carrierExtensions[headerName] = headerVal
                }
                warnings += MmsDecodeWarning.NON_STANDARD_HEADER_SKIPPED
                continue
            }

            val field = reader.readUnsignedByte()
            when (field) {
                Wap209Headers.MESSAGE_TYPE -> {
                    val octet = reader.readUnsignedByte()
                    acc.messageType = MmsMessageType.fromWireOctet(octet)
                        ?: throw MmsCodecException(
                            MmsDecodeFailureReason.UNSUPPORTED_OR_MISSING_MESSAGE_TYPE,
                            "Unsupported WAP-209 X-Mms-Message-Type code",
                        )
                }
                Wap209Headers.TRANSACTION_ID -> {
                    acc.transactionId = reader.readNullTerminatedAscii()
                }
                Wap209Headers.MMS_VERSION -> {
                    val octet = reader.readUnsignedByte()
                    if ((octet and 0x80) == 0) {
                        throw MmsCodecException(
                            MmsDecodeFailureReason.MALFORMED_INTEGER,
                            "Invalid X-Mms-MMS-Version Short-integer",
                        )
                    }
                    acc.mmsVersion = MmsVersion.fromWireOctet(octet)
                }
                Wap209Headers.DATE -> {
                    acc.dateEpochSeconds = reader.readLongInteger()
                }
                Wap209Headers.FROM -> {
                    acc.from = readFromHeader(reader, warnings)
                }
                Wap209Headers.TO -> {
                    acc.to += MmsAddress.fromWireEncodedText(reader.readEncodedStringValue())
                }
                Wap209Headers.CC -> {
                    acc.cc += MmsAddress.fromWireEncodedText(reader.readEncodedStringValue())
                }
                Wap209Headers.BCC -> {
                    acc.bcc += MmsAddress.fromWireEncodedText(reader.readEncodedStringValue())
                }
                Wap209Headers.SUBJECT -> {
                    acc.subject = reader.readEncodedStringValue()
                }
                Wap209Headers.MESSAGE_CLASS -> {
                    val next = reader.peekUnsignedByte()
                    acc.messageClass =
                        if ((next and 0x80) != 0) {
                            MmsMessageClass.fromWireOctet(reader.readUnsignedByte())
                        } else {
                            MmsMessageClass.fromToken(reader.readNullTerminatedAscii())
                        }
                }
                Wap209Headers.MESSAGE_ID -> {
                    acc.messageId = reader.readNullTerminatedAscii()
                }
                Wap209Headers.MESSAGE_SIZE -> {
                    acc.messageSizeBytes = reader.readIntegerValue()
                }
                Wap209Headers.EXPIRY -> {
                    val (secs, isRel) = readTimeTokenHeader(reader)
                    acc.expirySeconds = secs
                    acc.expiryIsRelative = isRel
                }
                Wap209Headers.DELIVERY_TIME -> {
                    readTimeTokenHeader(reader)
                }
                Wap209Headers.PRIORITY -> {
                    acc.priority = MmsPriority.fromWireOctet(reader.readUnsignedByte())
                }
                Wap209Headers.DELIVERY_REPORT -> {
                    acc.deliveryReport = readBooleanOctet(reader)
                }
                Wap209Headers.READ_REPORT -> {
                    acc.readReport = readBooleanOctet(reader)
                }
                Wap209Headers.REPORT_ALLOWED -> {
                    acc.reportAllowed = readBooleanOctet(reader)
                }
                Wap209Headers.SENDER_VISIBILITY -> {
                    reader.readUnsignedByte()
                }
                Wap209Headers.RESPONSE_STATUS -> {
                    acc.responseStatus = MmsResponseStatus.fromWireOctet(reader.readUnsignedByte())
                }
                Wap209Headers.RESPONSE_TEXT -> {
                    acc.responseText = reader.readEncodedStringValue()
                }
                Wap209Headers.STATUS -> {
                    acc.status = MmsDeliveryStatus.fromWireOctet(reader.readUnsignedByte())
                }
                Wap209Headers.CONTENT_LOCATION -> {
                    acc.contentLocation = reader.readNullTerminatedAscii()
                }
                Wap209Headers.RETRIEVE_STATUS -> {
                    acc.retrieveStatus = MmsRetrieveStatus.fromWireOctet(reader.readUnsignedByte())
                }
                Wap209Headers.RETRIEVE_TEXT -> {
                    acc.retrieveText = reader.readEncodedStringValue()
                }
                Wap209Headers.READ_STATUS -> {
                    reader.readUnsignedByte()
                }
                Wap209Headers.CONTENT_TYPE -> {
                    // Per WAP-209 Sections 6.1 & 6.3, Content-Type terminates the header block
                    acc.contentType = WspContentTypeCodec.decode(reader)
                }
                else -> {
                    // Safely skip unknown OMA 1.2/1.3 or proprietary vendor binary headers (0x9C..0xFF)
                    reader.skipSelfFramingWspValue()
                    if (acc.carrierExtensions.size < MAX_CAPTURED_EXTENSION_HEADERS) {
                        acc.carrierExtensions["x-mms-0x${field.toString(16)}"] = "present"
                    }
                    warnings += MmsDecodeWarning.NON_STANDARD_HEADER_SKIPPED
                }
            }
        }

        val messageType =
            acc.messageType ?: throw MmsCodecException(
                MmsDecodeFailureReason.UNSUPPORTED_OR_MISSING_MESSAGE_TYPE,
                "Missing mandatory X-Mms-Message-Type header",
            )
        val version = acc.mmsVersion ?: MmsVersion.V1_2

        val pdu =
            when (messageType) {
                MmsMessageType.SEND_REQ -> buildSendReq(acc, version, reader, warnings)
                MmsMessageType.SEND_CONF -> buildSendConf(acc, version)
                MmsMessageType.NOTIFICATION_IND -> buildNotificationInd(acc, version)
                MmsMessageType.NOTIFY_RESP_IND -> buildNotifyRespInd(acc, version)
                MmsMessageType.RETRIEVE_CONF -> buildRetrieveConf(acc, version, reader, warnings)
                MmsMessageType.ACKNOWLEDGE_IND -> buildAcknowledgeInd(acc, version)
                MmsMessageType.DELIVERY_IND -> buildDeliveryInd(acc, version)
            }

        return MmsDecodeResult.Success(pdu = pdu, warnings = warnings)
    }

    private fun buildSendReq(
        acc: ParsedHeaders,
        version: MmsVersion,
        reader: BoundedWspReader,
        warnings: MutableSet<MmsDecodeWarning>,
    ): SendReqPdu {
        val txId =
            acc.transactionId?.takeIf { it.isNotBlank() } ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Send.req missing X-Mms-Transaction-ID",
            )
        if (acc.to.isEmpty() && acc.cc.isEmpty() && acc.bcc.isEmpty()) {
            throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Send.req missing recipient address",
            )
        }
        val ct =
            acc.contentType ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Send.req missing Content-Type",
            )
        val parts = decodeBodyParts(reader, ct, warnings)
        return SendReqPdu(
            transactionId = txId,
            mmsVersion = version,
            dateEpochSeconds = acc.dateEpochSeconds,
            from = acc.from,
            to = acc.to.toList(),
            cc = acc.cc.toList(),
            bcc = acc.bcc.toList(),
            subject = acc.subject,
            messageClass = acc.messageClass ?: MmsMessageClass.PERSONAL,
            expirySeconds = acc.expirySeconds ?: SendReqPdu.DEFAULT_EXPIRY_RELATIVE_SECONDS,
            expiryIsRelative = acc.expiryIsRelative,
            priority = acc.priority ?: MmsPriority.NORMAL,
            deliveryReport = acc.deliveryReport ?: false,
            readReport = acc.readReport ?: false,
            contentType = ct,
            parts = parts,
        )
    }

    private fun buildSendConf(
        acc: ParsedHeaders,
        version: MmsVersion,
    ): SendConfPdu {
        val txId =
            acc.transactionId?.takeIf { it.isNotBlank() } ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Send.conf missing X-Mms-Transaction-ID",
            )
        val status =
            acc.responseStatus ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Send.conf missing X-Mms-Response-Status",
            )
        return SendConfPdu(
            transactionId = txId,
            mmsVersion = version,
            responseStatus = status,
            messageId = acc.messageId,
            responseText = acc.responseText,
        )
    }

    private fun buildNotificationInd(
        acc: ParsedHeaders,
        version: MmsVersion,
    ): NotificationIndPdu {
        val txId =
            acc.transactionId?.takeIf { it.isNotBlank() } ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Notification.ind missing X-Mms-Transaction-ID",
            )
        val location =
            acc.contentLocation?.takeIf { it.isNotBlank() } ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Notification.ind missing X-Mms-Content-Location",
            )
        val msgSize =
            acc.messageSizeBytes ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Notification.ind missing X-Mms-Message-Size",
            )
        val expiry = acc.expirySeconds ?: SendReqPdu.DEFAULT_EXPIRY_RELATIVE_SECONDS
        return NotificationIndPdu(
            transactionId = txId,
            mmsVersion = version,
            from = acc.from,
            subject = acc.subject,
            messageClass = acc.messageClass ?: MmsMessageClass.PERSONAL,
            messageSizeBytes = msgSize,
            expirySeconds = expiry,
            expiryIsRelative = acc.expiryIsRelative,
            contentLocation = location,
            deliveryReport = acc.deliveryReport,
            carrierExtensionHeaders = acc.carrierExtensions.toMap(),
            messageId = acc.messageId,
            dateEpochSeconds = acc.dateEpochSeconds,
        )
    }

    private fun buildNotifyRespInd(
        acc: ParsedHeaders,
        version: MmsVersion,
    ): NotifyRespIndPdu {
        val txId =
            acc.transactionId?.takeIf { it.isNotBlank() } ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "NotifyResp.ind missing X-Mms-Transaction-ID",
            )
        val status =
            acc.status ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "NotifyResp.ind missing X-Mms-Status",
            )
        return NotifyRespIndPdu(
            transactionId = txId,
            mmsVersion = version,
            status = status,
            reportAllowed = acc.reportAllowed,
        )
    }

    private fun buildRetrieveConf(
        acc: ParsedHeaders,
        version: MmsVersion,
        reader: BoundedWspReader,
        warnings: MutableSet<MmsDecodeWarning>,
    ): RetrieveConfPdu {
        val retrieveStatus = acc.retrieveStatus ?: MmsRetrieveStatus.OK
        val contentType = acc.contentType
        if (contentType == null && retrieveStatus == MmsRetrieveStatus.OK) {
            throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Retrieve.conf missing Content-Type on OK response",
            )
        }
        val effectiveCt = contentType ?: WspContentType(WspContentTypeCodec.MIME_MULTIPART_MIXED)
        val parts =
            if (contentType != null && reader.hasRemaining) {
                decodeBodyParts(reader, contentType, warnings)
            } else {
                emptyList()
            }
        return RetrieveConfPdu(
            transactionId = acc.transactionId,
            mmsVersion = version,
            messageId = acc.messageId,
            dateEpochSeconds = acc.dateEpochSeconds ?: 0L,
            from = acc.from,
            to = acc.to.toList(),
            cc = acc.cc.toList(),
            subject = acc.subject,
            messageClass = acc.messageClass ?: MmsMessageClass.PERSONAL,
            priority = acc.priority ?: MmsPriority.NORMAL,
            deliveryReport = acc.deliveryReport,
            readReport = acc.readReport,
            retrieveStatus = retrieveStatus,
            retrieveText = acc.retrieveText,
            contentType = effectiveCt,
            parts = parts,
            carrierExtensionHeaders = acc.carrierExtensions.toMap(),
        )
    }

    private fun buildAcknowledgeInd(
        acc: ParsedHeaders,
        version: MmsVersion,
    ): AcknowledgeIndPdu {
        val txId =
            acc.transactionId?.takeIf { it.isNotBlank() } ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Acknowledge.ind missing X-Mms-Transaction-ID",
            )
        return AcknowledgeIndPdu(
            transactionId = txId,
            mmsVersion = version,
            reportAllowed = acc.reportAllowed,
        )
    }

    private fun buildDeliveryInd(
        acc: ParsedHeaders,
        version: MmsVersion,
    ): DeliveryIndPdu {
        val msgId =
            acc.messageId?.takeIf { it.isNotBlank() } ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Delivery.ind missing Message-ID",
            )
        if (acc.to.isEmpty()) {
            throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Delivery.ind missing To recipient",
            )
        }
        val date =
            acc.dateEpochSeconds ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Delivery.ind missing Date",
            )
        val status =
            acc.status ?: throw MmsCodecException(
                MmsDecodeFailureReason.MISSING_REQUIRED_HEADER,
                "Delivery.ind missing X-Mms-Status",
            )
        return DeliveryIndPdu(
            mmsVersion = version,
            messageId = msgId,
            to = acc.to.toList(),
            dateEpochSeconds = date,
            status = status,
        )
    }

    private fun decodeBodyParts(
        reader: BoundedWspReader,
        envelopeContentType: WspContentType,
        warnings: MutableSet<MmsDecodeWarning>,
    ): List<MmsPart> {
        if (!reader.hasRemaining) return emptyList()
        val isMultipart = envelopeContentType.normalizedMimeType.startsWith("application/vnd.wap.multipart.")
        if (!isMultipart) {
            warnings += MmsDecodeWarning.NON_MULTIPART_BODY_WRAPPED
            val singlePayload = reader.readRemainingBytes()
            return listOf(
                MmsPart(
                    contentType = envelopeContentType.normalizedMimeType,
                    payload = singlePayload,
                    charsetMibEnum = envelopeContentType.charsetMibEnum,
                    name = envelopeContentType.nameParam,
                    filename = envelopeContentType.filenameParam,
                ),
            )
        }

        val nEntries = reader.readUintvar()
        if (nEntries > reader.limits.maxParts) {
            throw MmsCodecException(
                MmsDecodeFailureReason.PART_COUNT_EXCEEDS_LIMIT,
                "Multipart nEntries exceeds maxParts limit",
            )
        }
        // Each WSP multipart entry requires at least 3 bytes (HeadersLen >= 1, DataLen >= 0, ContentType >= 1)
        if (nEntries.toLong() * 3L > reader.remaining.toLong()) {
            throw MmsCodecException(
                MmsDecodeFailureReason.PART_BOUNDS_EXCEED_PAYLOAD,
                "Declared multipart entry count cannot fit in remaining payload bytes",
            )
        }

        val parts = ArrayList<MmsPart>(nEntries)
        repeat(nEntries) {
            val headersLen = reader.readUintvar()
            if (headersLen <= 0) {
                throw MmsCodecException(
                    MmsDecodeFailureReason.INVALID_CONTENT_TYPE,
                    "Multipart entry declared zero HeadersLen",
                )
            }
            if (headersLen > reader.limits.maxPartHeaderBytes) {
                throw MmsCodecException(
                    MmsDecodeFailureReason.HEADER_EXCEEDS_MAX_BYTES,
                    "Multipart entry HeadersLen exceeds maxPartHeaderBytes",
                )
            }
            val dataLen = reader.readUintvar()
            if (dataLen < 0 || headersLen.toLong() + dataLen.toLong() > reader.remaining.toLong()) {
                throw MmsCodecException(
                    MmsDecodeFailureReason.PART_BOUNDS_EXCEED_PAYLOAD,
                    "Multipart entry HeadersLen + DataLen exceeds remaining payload",
                )
            }

            val headerSlice =
                reader.readBoundedSlice(
                    byteCount = headersLen,
                    capBytes = reader.limits.maxPartHeaderBytes,
                    capReason = MmsDecodeFailureReason.HEADER_EXCEEDS_MAX_BYTES,
                )
            val partCt = WspContentTypeCodec.decode(headerSlice)
            var contentLocation: String? = null
            var contentId: String? = null
            var contentDisposition: String? = null
            val partExtHeaders = LinkedHashMap<String, String>()

            while (headerSlice.hasRemaining) {
                val lead = headerSlice.peekUnsignedByte()
                if ((lead and 0x80) != 0) {
                    val code = headerSlice.readShortInteger()
                    when (code) {
                        WSP_PART_HEADER_CONTENT_LOCATION,
                        WSP_PART_HEADER_X_WAP_CONTENT_URI,
                        -> {
                            contentLocation = headerSlice.readNullTerminatedAscii(stripDoubleQuote = true)
                        }
                        WSP_PART_HEADER_CONTENT_ID -> {
                            contentId = headerSlice.readNullTerminatedAscii(stripDoubleQuote = true)
                        }
                        WSP_PART_HEADER_CONTENT_DISPOSITION,
                        WSP_PART_HEADER_CONTENT_DISPOSITION_LEGACY,
                        -> {
                            contentDisposition = readContentDisposition(headerSlice)
                        }
                        else -> {
                            headerSlice.skipSelfFramingWspValue()
                            if (partExtHeaders.size < MAX_CAPTURED_EXTENSION_HEADERS) {
                                partExtHeaders["x-wsp-part-0x${code.toString(16)}"] = "present"
                            }
                            warnings += MmsDecodeWarning.NON_STANDARD_HEADER_SKIPPED
                        }
                    }
                } else if (lead >= 0x20) {
                    val hName = headerSlice.readNullTerminatedAscii().trim()
                    val hVal =
                        if (headerSlice.hasRemaining) {
                            headerSlice.readNullTerminatedAscii(stripDoubleQuote = true)
                        } else {
                            ""
                        }
                    when (hName.lowercase(Locale.ROOT)) {
                        "content-id" -> contentId = hVal
                        "content-location" -> contentLocation = hVal
                        "content-disposition" -> contentDisposition = hVal
                        else ->
                            if (hName.isNotEmpty() && partExtHeaders.size < MAX_CAPTURED_EXTENSION_HEADERS) {
                                partExtHeaders[hName] = hVal
                                warnings += MmsDecodeWarning.NON_STANDARD_HEADER_SKIPPED
                            }
                    }
                } else {
                    throw MmsCodecException(
                        MmsDecodeFailureReason.CORRUPT_HEADER_VALUE,
                        "Invalid WSP part header field octet",
                    )
                }
            }

            val payloadBytes = reader.readBoundedBytes(dataLen)
            parts +=
                MmsPart(
                    contentType = partCt.normalizedMimeType,
                    payload = payloadBytes,
                    contentId = contentId,
                    contentLocation = contentLocation ?: partCt.filenameParam ?: partCt.nameParam,
                    charsetMibEnum = partCt.charsetMibEnum,
                    name = partCt.nameParam,
                    filename = partCt.filenameParam,
                    contentDisposition = contentDisposition,
                    carrierExtensionHeaders = partExtHeaders,
                )
        }
        return parts
    }

    private fun readContentDisposition(slice: BoundedWspReader): String {
        if (!slice.hasRemaining) return ""
        val next = slice.peekUnsignedByte()
        return when {
            next in 0..31 -> {
                val len = slice.readValueLength()
                val sub = slice.readBoundedSlice(len, capBytes = slice.limits.maxPartHeaderBytes)
                if (!sub.hasRemaining) return ""
                val token = sub.readUnsignedByte()
                when (token) {
                    0x80 -> "form-data"
                    0x81 -> "attachment"
                    0x82 -> "inline"
                    else -> "disposition-0x${token.toString(16)}"
                }
            }
            (next and 0x80) != 0 -> {
                when (val token = slice.readUnsignedByte()) {
                    0x80 -> "form-data"
                    0x81 -> "attachment"
                    0x82 -> "inline"
                    else -> "disposition-0x${token.toString(16)}"
                }
            }
            else -> slice.readNullTerminatedAscii(stripDoubleQuote = true)
        }
    }

    private fun writeHeaderOctet(
        writer: WspByteWriter,
        field: Int,
        octetValue: Int,
    ) {
        writer.writeOctet(field)
        writer.writeOctet(octetValue)
    }

    private fun writeHeaderShortInt(
        writer: WspByteWriter,
        field: Int,
        shortInt: Int,
    ) {
        writer.writeOctet(field)
        writer.writeShortInteger(shortInt)
    }

    private fun writeHeaderLongInt(
        writer: WspByteWriter,
        field: Int,
        value: Long,
    ) {
        writer.writeOctet(field)
        writer.writeLongInteger(value)
    }

    private fun writeHeaderBoolean(
        writer: WspByteWriter,
        field: Int,
        flag: Boolean,
    ) {
        writer.writeOctet(field)
        writer.writeOctet(if (flag) Wap209Headers.BOOL_YES else Wap209Headers.BOOL_NO)
    }

    private fun writeHeaderText(
        writer: WspByteWriter,
        field: Int,
        text: String,
    ) {
        writer.writeOctet(field)
        writer.writeTextString(text)
    }

    private fun writeHeaderEncodedText(
        writer: WspByteWriter,
        field: Int,
        encoded: MmsEncodedText,
    ) {
        writer.writeOctet(field)
        writer.writeEncodedStringValue(encoded)
    }

    private fun writeFromHeader(
        writer: WspByteWriter,
        from: MmsAddress?,
    ) {
        writer.writeOctet(Wap209Headers.FROM)
        if (from == null) {
            writer.writeValueLength(1)
            writer.writeOctet(Wap209Headers.TOKEN_INSERT_ADDRESS)
        } else {
            val inner = WspByteWriter(48)
            inner.writeOctet(Wap209Headers.TOKEN_ADDRESS_PRESENT)
            inner.writeEncodedStringValue(from.toWireEncodedText())
            val bytes = inner.toByteArray()
            writer.writeValueLength(bytes.size)
            writer.writeBytes(bytes)
        }
    }

    private fun readFromHeader(
        reader: BoundedWspReader,
        warnings: MutableSet<MmsDecodeWarning>,
    ): MmsAddress? {
        val len = reader.readValueLength()
        if (len == 0) return null
        val sub =
            reader.readBoundedSlice(
                byteCount = len,
                capBytes = reader.limits.maxStringBytes,
                capReason = MmsDecodeFailureReason.STRING_EXCEEDS_MAX_BYTES,
            )
        if (!sub.hasRemaining) return null
        return when (sub.peekUnsignedByte()) {
            Wap209Headers.TOKEN_INSERT_ADDRESS -> {
                sub.readUnsignedByte()
                null
            }
            Wap209Headers.TOKEN_ADDRESS_PRESENT -> {
                sub.readUnsignedByte()
                if (sub.hasRemaining) {
                    MmsAddress.fromWireEncodedText(sub.readEncodedStringValue())
                } else {
                    null
                }
            }
            else -> {
                // Non-standard carrier gateway omitting 0x80 Address-present-token inside From Value-length
                warnings += MmsDecodeWarning.NON_STANDARD_FROM_TOKEN
                MmsAddress.fromWireEncodedText(sub.readEncodedStringValue())
            }
        }
    }

    private fun writeTimeTokenHeader(
        writer: WspByteWriter,
        headerField: Int,
        seconds: Long,
        isRelative: Boolean,
    ) {
        val inner = WspByteWriter(12)
        inner.writeOctet(
            if (isRelative) Wap209Headers.TOKEN_RELATIVE_TIME else Wap209Headers.TOKEN_ABSOLUTE_TIME,
        )
        inner.writeLongInteger(seconds.coerceAtLeast(0L))
        val bytes = inner.toByteArray()
        writer.writeOctet(headerField)
        writer.writeValueLength(bytes.size)
        writer.writeBytes(bytes)
    }

    private fun readTimeTokenHeader(reader: BoundedWspReader): Pair<Long, Boolean> {
        val len = reader.readValueLength()
        if (len <= 0) {
            throw MmsCodecException(
                MmsDecodeFailureReason.CORRUPT_HEADER_VALUE,
                "Empty time-token header value",
            )
        }
        val sub =
            reader.readBoundedSlice(
                byteCount = len,
                capBytes = 32,
                capReason = MmsDecodeFailureReason.CORRUPT_HEADER_VALUE,
            )
        val token = sub.readUnsignedByte()
        val isRelative =
            when (token) {
                Wap209Headers.TOKEN_ABSOLUTE_TIME -> false
                Wap209Headers.TOKEN_RELATIVE_TIME -> true
                else -> throw MmsCodecException(
                    MmsDecodeFailureReason.CORRUPT_HEADER_VALUE,
                    "Invalid Absolute/Relative token in time header",
                )
            }
        val seconds = sub.readIntegerValue()
        return seconds to isRelative
    }

    private fun readBooleanOctet(reader: BoundedWspReader): Boolean =
        when (reader.readUnsignedByte()) {
            Wap209Headers.BOOL_YES -> true
            Wap209Headers.BOOL_NO -> false
            else -> throw MmsCodecException(
                MmsDecodeFailureReason.CORRUPT_HEADER_VALUE,
                "Invalid Yes/No boolean octet in WAP-209 header",
            )
        }

    private class ParsedHeaders {
        var messageType: MmsMessageType? = null
        var transactionId: String? = null
        var mmsVersion: MmsVersion? = null
        var dateEpochSeconds: Long? = null
        var from: MmsAddress? = null
        val to = mutableListOf<MmsAddress>()
        val cc = mutableListOf<MmsAddress>()
        val bcc = mutableListOf<MmsAddress>()
        var subject: MmsEncodedText? = null
        var messageClass: MmsMessageClass? = null
        var messageId: String? = null
        var messageSizeBytes: Long? = null
        var expirySeconds: Long? = null
        var expiryIsRelative: Boolean = true
        var priority: MmsPriority? = null
        var deliveryReport: Boolean? = null
        var readReport: Boolean? = null
        var reportAllowed: Boolean? = null
        var responseStatus: MmsResponseStatus? = null
        var responseText: MmsEncodedText? = null
        var status: MmsDeliveryStatus? = null
        var contentLocation: String? = null
        var retrieveStatus: MmsRetrieveStatus? = null
        var retrieveText: MmsEncodedText? = null
        var contentType: WspContentType? = null
        val carrierExtensions = LinkedHashMap<String, String>()
    }
}
