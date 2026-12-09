package com.mysmsapp.privatesms.intelligence.classifier

import android.content.Context
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.IntelligencePluginKind
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.VersionedIntelligencePlugin
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.RulePackLoader
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Versioned on-device message classifier plugin contract registered via Hilt multibinding.
 */
interface MessageClassifierPlugin : VersionedIntelligencePlugin {
    override val kind: IntelligencePluginKind
        get() = IntelligencePluginKind.CLASSIFIER

    fun classify(
        sms: IncomingSms,
        userRules: List<ScopedMoveRule> = emptyList(),
        singleOverride: SingleMessageOverride? = null,
    ): ClassificationDecision
}

/**
 * Deterministic TRAI + content-intent joint scorer classifier backed by bundled JSON rule pack.
 */
@Singleton
class JointRuleMessageClassifierPlugin(
    private val scorer: JointSmsScorer,
) : MessageClassifierPlugin {

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        scorer = JointSmsScorer(RulePackLoader.loadDefault(context)),
    )

    override val pluginId: String = PLUGIN_ID

    override val rulePackVersion: String
        get() = scorer.rulePackVersion

    override fun classify(
        sms: IncomingSms,
        userRules: List<ScopedMoveRule>,
        singleOverride: SingleMessageOverride?,
    ): ClassificationDecision = scorer.classify(
        sms = sms,
        scopedRules = userRules,
        singleMessageOverrides = singleOverride?.let { mapOf(it.messageId to it) } ?: emptyMap(),
    )

    companion object {
        const val PLUGIN_ID = "classifier.joint_trai"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ClassifierPluginModule {
    @Binds
    @IntoSet
    abstract fun bindJointClassifierPlugin(
        impl: JointRuleMessageClassifierPlugin,
    ): MessageClassifierPlugin

    @Binds
    @IntoSet
    abstract fun bindJointClassifierAsVersionedPlugin(
        impl: JointRuleMessageClassifierPlugin,
    ): VersionedIntelligencePlugin
}
