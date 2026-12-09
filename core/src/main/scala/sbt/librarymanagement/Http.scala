package sbt.librarymanagement

import gigahorse._, support.apachehttp.Gigahorse
import scala.concurrent.duration.DurationInt
import sbt.internal.librarymanagement.UserAgentHttpClient

object Http {

  /**
   * A shared HTTP client. Requests without a `User-Agent` header get the User-Agent described in `userAgent`.
   */
  lazy val http: HttpClient = {
    val ua = userAgent
    new UserAgentHttpClient(
      Gigahorse.http(gigahorse.Config().withReadTimeout(60.minutes).withUserAgent(ua)),
      ua
    )
  }

  /**
   * The User-Agent sent by `http`: the `sbt.http.agent` Java system property when set,
   * otherwise e.g. `sbt-librarymanagement/1.13 (+https://github.com/sbt/librarymanagement)`.
   */
  private[sbt] def userAgent: String =
    UserAgentHttpClient.fromSystemProperty.getOrElse(UserAgentHttpClient.default)
}
