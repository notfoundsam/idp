package idp.sharedkernel.security

import idp.sharedkernel.tenant.Feature

/** The tenant's plan or a grant must hold [feature]. Checked after the role, so only a caller who may send the message learns of it. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class RequiresFeature(
    val feature: Feature,
)

/** For a message that asks for more than its [RequiresFeature] only with some of what it can carry. */
interface MayRequireFeatures {
    val alsoRequired: Set<Feature>
}

class FeatureRequiredException(
    val feature: Feature,
) : RuntimeException("Feature $feature required")
