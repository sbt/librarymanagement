package sbt.internal.librarymanagement

import java.net.{ InetSocketAddress, URI }
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import scala.collection.JavaConverters._
import com.sun.net.httpserver.{ HttpExchange, HttpServer }
import org.apache.ivy.util.url.IvyUserAgent
import sbt.io.IO
import sbt.io.syntax._
import sbt.librarymanagement._
import sbt.librarymanagement.ivy._

object UserAgentSpec extends BaseIvySpecification {
  private val SbtToken = "sbt/1.13 (+https://www.scala-sbt.org/)"
  private val Expected =
    "sbt-ivy/2.3 (+https://github.com/sbt/ivy) sbt/1.13 (+https://www.scala-sbt.org/)"

  private val dep = ModuleID("org.example", "dep", "1.0").withConfigurations(Some("compile"))

  test("Ivy resolution sends sbt's User-Agent") {
    withRepo { repo =>
      update(moduleFor(repo, Vector(dep), Some(SbtToken)))
      assertUserAgents(repo, "GET", Expected)
    }
  }

  test("Remote Ivy settings and resolution through them send sbt's User-Agent") {
    withRepo { repo =>
      repo.put(
        "/ivysettings.xml",
        s"""|<ivysettings>
            |  <settings defaultResolver="ua-repo"/>
            |  <caches defaultCacheDir="${(currentTarget / "cache").getAbsolutePath}"/>
            |  <resolvers>
            |    <ibiblio name="ua-repo" m2compatible="true" root="${repo.url}"/>
            |  </resolvers>
            |</ivysettings>
            |""".stripMargin
      )
      val conf = ExternalIvyConfiguration()
        .withBaseDirectory(currentBase)
        .withUri(new URI(s"${repo.url}ivysettings.xml"))
        .withLog(log)
        .withUserAgent(SbtToken)
      update(moduleWith(conf, Vector(dep)))
      assert(repo.paths("GET").contains("/ivysettings.xml"))
      assert(repo.paths("GET").contains("/org/example/dep/1.0/dep-1.0.jar"))
      assertUserAgents(repo, "GET", Expected)
    }
  }

  test("Ivy publishing sends sbt's User-Agent") {
    withRepo { repo =>
      val module = moduleFor(repo, Vector.empty, Some(SbtToken))
      val jar = currentTarget / "foo-0.1.0.jar"
      val pom = currentTarget / "foo-0.1.0.pom"
      IO.write(jar, "jar")
      IO.write(pom, "<project/>")
      val config = mkPublishConfiguration(
        repo.resolver,
        Map(Artifact("foo") -> jar, Artifact.pom("foo") -> pom)
      )
      ivyPublish(module, config)
      assertUserAgents(repo, "PUT", Expected)
      assert(repo.paths("PUT").exists(_.endsWith("/com/example/foo/0.1.0/foo-0.1.0.jar")))
    }
  }

  test("sbt.http.agent overrides the whole User-Agent") {
    withRepo { repo =>
      withSystemProperty("sbt.http.agent", "custom-agent/9.9") {
        update(moduleFor(repo, Vector(dep), Some(SbtToken)))
      }
      assertUserAgents(repo, "GET", "custom-agent/9.9")
    }
  }

  test("without a userAgent, Ivy only sends its own token") {
    withRepo { repo =>
      update(moduleFor(repo, Vector(dep), None))
      assertUserAgents(repo, "GET", IvyUserAgent.getDefault)
    }
  }

  test("userAgent chains the tool token after Ivy's own") {
    assert(IvySbt.userAgent(s" $SbtToken ") == Expected)
  }

  // --- helpers ---

  private def assertUserAgents(repo: Repo, method: String, expected: String): Unit = {
    val uas = repo.userAgents(method)
    assert(uas.nonEmpty, s"the repository received no $method request")
    assert(uas.forall(_ == expected), s"expected $expected, got ${uas.distinct.mkString(", ")}")
  }

  private def moduleFor(
      repo: Repo,
      deps: Vector[ModuleID],
      userAgent: Option[String]
  ): IvySbt#Module = {
    val conf = InlineIvyConfiguration()
      .withPaths(IvyPaths(currentBase, Some(currentTarget)))
      .withResolvers(Vector(repo.resolver))
      .withOtherResolvers(Vector(repo.resolver))
      .withChecksums(Vector.empty)
      .withResolutionCacheDir(currentTarget / "resolution-cache")
      .withLog(log)
      .withUserAgent(userAgent)
    moduleWith(conf, deps)
  }

  private def moduleWith(conf: IvyConfiguration, deps: Vector[ModuleID]): IvySbt#Module = {
    val moduleSetting = ModuleDescriptorConfiguration(defaultModuleId, ModuleInfo("foo"))
      .withDependencies(deps)
      .withConfigurations(configurations)
    val ivySbt = new IvySbt(conf)
    new ivySbt.Module(moduleSetting)
  }

  private def withSystemProperty[A](key: String, value: String)(f: => A): A = {
    val old = sys.props.get(key)
    sys.props(key) = value
    try f
    finally {
      old match {
        case Some(v) => sys.props(key) = v
        case None    => sys.props -= key
      }
      ()
    }
  }

  private def withRepo[A](f: Repo => A): A = {
    IO.delete(currentTarget)
    val repo = new Repo
    try f(repo)
    finally {
      repo.stop()
      // Ivy's User-Agent is JVM-wide: don't leak ours into other specs.
      IvyUserAgent.set(null)
      IO.delete(currentTarget)
    }
  }

  /** A Maven repository on localhost, recording the User-Agent of each request. */
  private final class Repo {
    private val requests = new ConcurrentLinkedQueue[(String, String, String)]
    private val files = new ConcurrentHashMap[String, Array[Byte]]
    files.put("/org/example/dep/1.0/dep-1.0.pom", pomOf("org.example", "dep", "1.0"))
    files.put("/org/example/dep/1.0/dep-1.0.jar", "jar".getBytes("UTF-8"))

    private val server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/", (exchange: HttpExchange) => handle(exchange))
    server.start()

    val url: String = s"http://127.0.0.1:${server.getAddress.getPort}/"
    val resolver: Resolver = MavenRepository("ua-repo", url).withAllowInsecureProtocol(true)

    def userAgents(method: String): List[String] =
      requests.asScala.toList.collect { case (`method`, _, ua) => ua }
    def paths(method: String): List[String] =
      requests.asScala.toList.collect { case (`method`, path, _) => path }

    def put(path: String, content: String): Unit = {
      files.put(path, content.getBytes("UTF-8"))
      ()
    }

    def stop(): Unit = server.stop(0)

    private def handle(exchange: HttpExchange): Unit =
      try {
        val method = exchange.getRequestMethod
        val path = exchange.getRequestURI.getPath
        requests.add(
          (method, path, String.valueOf(exchange.getRequestHeaders.getFirst("User-Agent")))
        )
        method match {
          case "PUT" =>
            files.put(path, IO.readBytes(exchange.getRequestBody))
            exchange.sendResponseHeaders(201, -1)
          case "GET" | "HEAD" =>
            Option(files.get(path)) match {
              case Some(bytes) if method == "GET" =>
                exchange.sendResponseHeaders(200, bytes.length.toLong)
                exchange.getResponseBody.write(bytes)
              case Some(bytes) =>
                exchange.getResponseHeaders.add("Content-Length", bytes.length.toString)
                exchange.sendResponseHeaders(200, -1)
              case None => exchange.sendResponseHeaders(404, -1)
            }
          case _ => exchange.sendResponseHeaders(405, -1)
        }
      } finally exchange.close()

    private def pomOf(org: String, name: String, version: String): Array[Byte] =
      s"""|<?xml version="1.0" encoding="UTF-8"?>
          |<project xmlns="http://maven.apache.org/POM/4.0.0">
          |  <modelVersion>4.0.0</modelVersion>
          |  <groupId>$org</groupId>
          |  <artifactId>$name</artifactId>
          |  <version>$version</version>
          |  <packaging>jar</packaging>
          |</project>
          |""".stripMargin.getBytes("UTF-8")
  }
}
