package archfixtures.adminfeatures.audience.admin.application.command

import idp.sharedkernel.bus.Command
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.tenant.Feature

class Violation : Command<Unit>

@RequiresFeature(Feature.CONSOLE_USERS)
class Paid : Command<Unit>
