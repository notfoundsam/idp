package archfixtures.callingonlyinworker.app

import archfixtures.callingonlyinworker.outbound.application.OutboundSync

@Suppress("unused")
class Violation(
    private val sync: OutboundSync,
)
