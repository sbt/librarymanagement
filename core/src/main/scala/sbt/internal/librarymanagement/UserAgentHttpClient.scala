/*
 * sbt
 * Copyright 2011 - 2018, Lightbend, Inc.
 * Copyright 2008 - 2010, Mark Harrah
 * Licensed under Apache License 2.0 (see LICENSE)
 */

package sbt.internal.librarymanagement

import java.io.File
import java.util.Locale
import scala.concurrent.{ ExecutionContext, Future }
import gigahorse._

/**
 * An [[HttpClient]] adding a `User-Agent` header to requests that don't have one.
 *
 * Needed because Gigahorse's Apache HttpClient backend ignores `Config.userAgentOpt`.
 */
private[sbt] final class UserAgentHttpClient(underlying0: HttpClient, userAgent: String)
    extends HttpClient {
  private def withUserAgent(request: Request): Request =
    if (request.headers.keys.exists(_.toLowerCase(Locale.ROOT) == "user-agent")) request
    else request.addHeaders("User-Agent" -> userAgent)

  override def underlying[A]: A = underlying0.underlying[A]
  override def close(): Unit = underlying0.close()
  override def run(request: Request): Future[FullResponse] =
    underlying0.run(withUserAgent(request))
  override def run[A](request: Request, f: FullResponse => A): Future[A] =
    underlying0.run(withUserAgent(request), f)
  override def run[A](request: Request, lifter: FutureLifter[A])(implicit
      ec: ExecutionContext
  ): Future[Either[Throwable, A]] =
    underlying0.run(withUserAgent(request), lifter)
  override def download(request: Request, file: File): Future[File] =
    underlying0.download(withUserAgent(request), file)
  override def processFull(request: Request): Future[FullResponse] =
    underlying0.processFull(withUserAgent(request))
  override def processFull[A](request: Request, f: FullResponse => A): Future[A] =
    underlying0.processFull(withUserAgent(request), f)
  override def processFull[A](request: Request, lifter: FutureLifter[A])(implicit
      ec: ExecutionContext
  ): Future[Either[Throwable, A]] =
    underlying0.processFull(withUserAgent(request), lifter)
  override def websocket(request: Request)(
      handler: PartialFunction[WebSocketEvent, Unit]
  ): Future[WebSocket] =
    underlying0.websocket(withUserAgent(request))(handler)
}

private[sbt] object UserAgentHttpClient {

  /** Java system property overriding the whole User-Agent, shared with sbt and sbt's Ivy. */
  val SystemProperty: String = "sbt.http.agent"

  def fromSystemProperty: Option[String] =
    sys.props.get(SystemProperty).map(_.trim).filter(_.nonEmpty)

  /** e.g. `sbt-librarymanagement/1.13 (+https://github.com/sbt/librarymanagement)` */
  def default: String =
    s"sbt-librarymanagement/${majorMinor(LMVersion.version)} (+https://github.com/sbt/librarymanagement)"

  private val MajorMinor = """^(\d+)\.(\d+)(?:\D.*)?$""".r

  /** Only major.minor is sent, so that the User-Agent can't be used to track individual users. */
  def majorMinor(version: String): String = version match {
    case MajorMinor(major, minor) => s"$major.$minor"
    case _                        => version
  }
}
