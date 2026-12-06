package com.mysmsapp.lint

import com.android.tools.lint.checks.infrastructure.TestFiles.java
import com.android.tools.lint.checks.infrastructure.TestFiles.kotlin
import com.android.tools.lint.checks.infrastructure.TestLintTask.lint
import com.android.tools.lint.checks.infrastructure.TestMode
import org.junit.Test

class ForbiddenHttpClientDetectorTest {

    @Test
    fun `clean AOSP PDU usage in core telephony passes with zero errors`() {
        lint()
            .files(
                kotlin(
                    """
                    package com.mysmsapp.privatesms.core.telephony

                    class PduCodecSmoke {
                        fun encodeHeader(): ByteArray = byteArrayOf(0x8C.toByte(), 0x80.toByte())
                    }
                    """.trimIndent()
                )
            )
            .issues(
                ForbiddenHttpClientDetector.HTTP_CLIENT_OUTSIDE_BACKUP_ISSUE,
                ForbiddenHttpClientDetector.LEGACY_MMS_NETWORK_CLASS_ISSUE
            )
            .allowMissingSdk()
            .run()
            .expectClean()
    }

    @Test
    fun `importing OkHttpClient in core telephony fails lint gate`() {
        lint()
            .files(
                kotlin(
                    """
                    package okhttp3
                    class OkHttpClient
                    """.trimIndent()
                ),
                kotlin(
                    """
                    package com.mysmsapp.privatesms.core.telephony

                    import okhttp3.OkHttpClient

                    class BadTransport(private val client: OkHttpClient)
                    """.trimIndent()
                )
            )
            .issues(
                ForbiddenHttpClientDetector.HTTP_CLIENT_OUTSIDE_BACKUP_ISSUE,
                ForbiddenHttpClientDetector.LEGACY_MMS_NETWORK_CLASS_ISSUE
            )
            .allowMissingSdk()
            .skipTestModes(TestMode.IMPORT_ALIAS)
            .run()
            .expectContains("ForbiddenHttpClientOutsideBackup")
    }

    @Test
    fun `importing HttpURLConnection in core telephony fails lint gate`() {
        lint()
            .files(
                kotlin(
                    """
                    package com.mysmsapp.privatesms.core.telephony

                    import java.net.HttpURLConnection

                    class BadUrlTransport {
                        var conn: HttpURLConnection? = null
                    }
                    """.trimIndent()
                )
            )
            .issues(
                ForbiddenHttpClientDetector.HTTP_CLIENT_OUTSIDE_BACKUP_ISSUE,
                ForbiddenHttpClientDetector.LEGACY_MMS_NETWORK_CLASS_ISSUE
            )
            .allowMissingSdk()
            .skipTestModes(TestMode.IMPORT_ALIAS)
            .run()
            .expectContains("ForbiddenHttpClientOutsideBackup")
    }

    @Test
    fun `declaring legacy MmsHttpClient or TransactionService fails lint gate`() {
        lint()
            .files(
                java(
                    """
                    package com.android.mms.service_alt;

                    public class MmsHttpClient {
                    }
                    """.trimIndent()
                ),
                java(
                    """
                    package com.android.mms.transaction;

                    public class TransactionService {
                    }
                    """.trimIndent()
                )
            )
            .issues(
                ForbiddenHttpClientDetector.HTTP_CLIENT_OUTSIDE_BACKUP_ISSUE,
                ForbiddenHttpClientDetector.LEGACY_MMS_NETWORK_CLASS_ISSUE
            )
            .allowMissingSdk()
            .run()
            .expectErrorCount(2)
    }
}
