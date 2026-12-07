package sbt.librarymanagement

import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import scala.collection.JavaConverters._
import scala.concurrent.Await
import scala.concurrent.duration.DurationInt
import com.sun.net.httpserver.{ HttpExchange, HttpServer }
import gigahorse.support.apachehttp.Gigahorse
import sbt.internal.librarymanagement.UserAgentHttpClient
import verify.BasicTestSuite

object HttpUserAgentTest extends BasicTestSuite {
  private val DefaultPattern =
    """sbt-librarymanagement/\d+\.\d+ \(\+https://github\.com/sbt/librarymanagement\)"""

  test("Http.http sends librarymanagement's User-Agent by default") {
    withServer { (url, userAgents) =>
      Await.result(Http.http.processFull(Gigahorse.url(url)), 1.minute)
      val uas = userAgents()
      assert(uas.size == 1, uas.toString)
      assert(uas.head.matches(DefaultPattern), uas.head)
    }
  }

  test("Http.http keeps a User-Agent set on the request") {
    withServer { (url, userAgents) =>
      val req = Gigahorse.url(url).addHeaders("user-agent" -> "custom/1.0")
      Await.result(Http.http.processFull(req), 1.minute)
      assert(userAgents() == List("custom/1.0"), userAgents().toString)
    }
  }

  test("sbt.http.agent overrides the User-Agent") {
    val old = sys.props.get(UserAgentHttpClient.SystemProperty)
    sys.props(UserAgentHttpClient.SystemProperty) = "custom-agent/9.9"
    try assert(Http.userAgent == "custom-agent/9.9")
    finally {
      old match {
        case Some(v) => sys.props(UserAgentHttpClient.SystemProperty) = v
        case None    => sys.props -= UserAgentHttpClient.SystemProperty
      }
      ()
    }
  }

  test("only major.minor versions are sent") {
    assert(UserAgentHttpClient.majorMinor("1.13.1") == "1.13")
    assert(UserAgentHttpClient.majorMinor("1.14.0-M1") == "1.14")
    assert(UserAgentHttpClient.majorMinor("1.13.2-bin-20261207T000000") == "1.13")
    assert(UserAgentHttpClient.default.matches(DefaultPattern), UserAgentHttpClient.default)
  }

  private def withServer[A](f: (String, () => List[String]) => A): A = {
    val userAgents = new ConcurrentLinkedQueue[String]
    val server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext(
      "/",
      (exchange: HttpExchange) =>
        try {
          userAgents.add(String.valueOf(exchange.getRequestHeaders.getFirst("User-Agent")))
          exchange.sendResponseHeaders(200, -1)
        } finally exchange.close()
    )
    server.start()
    try f(s"http://127.0.0.1:${server.getAddress.getPort}/", () => userAgents.asScala.toList)
    finally server.stop(0)
  }
}
