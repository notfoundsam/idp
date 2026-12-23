package idp.sharedkernel.domain

import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.security.AccessDeniedException

/**
 * What a one-off runner reports as refused rather than as a crash. Exception texts can carry personal data, so a runner names the
 * type alone.
 */
fun RuntimeException.isRefusal(): Boolean =
    this is DomainRuleViolation || this is NotFound || this is VersionConflictException || this is AccessDeniedException
