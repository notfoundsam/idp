package idp.sharedkernel.testing

import idp.sharedkernel.web.SERVER_BUNDLE
import org.springframework.boot.ssl.SslBundles
import org.springframework.context.ApplicationContext
import javax.net.ssl.SSLContext

/** A client context that trusts only the certificate `ServerKey` made for this start of `app` or `ops`. */
fun ApplicationContext.trustServer(): SSLContext =
    trusting(
        getBean(SslBundles::class.java)
            .getBundle(SERVER_BUNDLE)
            .stores.keyStore!!
            .getCertificate(SERVER_BUNDLE),
    )
