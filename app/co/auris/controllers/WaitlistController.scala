// ─── app/co/auris/controllers/WaitlistController.scala ───────────────────────
//
// Pre-launch patient waitlist. Join and unsubscribe are unauthenticated and
// rate-limited; responses never reveal whether an email was already on the
// list. The admin listing exists so demand (by city / procedure) can guide
// which surgeons to recruit first.
//
// Also serves GET /api/config, the public feature flags the frontend reads
// before sign-in (currently just whether bookings are open).

package co.auris.controllers

import co.auris.actions.{JwtAuthAction, RateLimitAction}
import co.auris.models._
import co.auris.repositories.WaitlistRepository
import co.auris.services.NotificationService
import play.api.{Configuration, Logger}
import play.api.libs.json._
import play.api.mvc._

import java.security.SecureRandom
import java.time.{OffsetDateTime, ZoneOffset}
import java.util.{Base64, UUID}
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class WaitlistController @Inject() (
                                     cc:                  ControllerComponents,
                                     authAction:          JwtAuthAction,
                                     rateLimitAction:     RateLimitAction,
                                     waitlistRepository:  WaitlistRepository,
                                     notificationService: NotificationService,
                                     config:              Configuration
                                   )(implicit ec: ExecutionContext)
  extends AbstractController(cc) {

  private val logger       = Logger(getClass)
  private val random       = new SecureRandom()
  private val bookingsOpen = config.get[Boolean]("auris.features.bookingsOpen")

  private val EmailPattern   = "^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$".r
  private val MaxEmailLength = 254
  private val MaxFieldLength = 100
  private val MaxAdminRows   = 10000

  // ─── GET /api/config ───────────────────────────────────────────────────────

  def publicConfig: Action[AnyContent] = Action {
    Ok(Json.obj("bookingsOpen" -> bookingsOpen))
  }

  // ─── POST /api/waitlist ────────────────────────────────────────────────────

  def join: Action[JsValue] = (Action(parse.json) andThen rateLimitAction("waitlistJoin")).async { implicit request =>
    request.body.validate[JoinWaitlistRequest] match {
      case JsError(errors) =>
        Future.successful(BadRequest(validationError(errors)))

      case JsSuccess(req, _) =>
        val email     = req.email.trim.toLowerCase
        val procedure = clean(req.procedureInterest)
        val city      = clean(req.city)

        if (!req.consent) {
          Future.successful(BadRequest(apiError("CONSENT_REQUIRED", "Please agree to be contacted to join the waitlist.")))
        } else if (email.length > MaxEmailLength || EmailPattern.findFirstIn(email).isEmpty) {
          Future.successful(BadRequest(apiError("INVALID_EMAIL", "Enter a valid email address.")))
        } else if (procedure.exists(_.length > MaxFieldLength) || city.exists(_.length > MaxFieldLength)) {
          Future.successful(BadRequest(apiError("BAD_REQUEST", s"procedureInterest and city must be $MaxFieldLength characters or fewer.")))
        } else {
          val now   = OffsetDateTime.now(ZoneOffset.UTC)
          val entry = WaitlistEntry(UUID.randomUUID(), email, procedure, city, newToken(), now, now)

          waitlistRepository.insertIfAbsent(entry).map { inserted =>
            if (inserted) {
              notificationService.sendWaitlistConfirmation(email, entry.unsubscribeToken).failed.foreach { e =>
                logger.warn(s"Waitlist confirmation email failed: ${e.getMessage}")
              }
            }
            Ok(Json.obj("message" -> "You're on the list. We'll email you as soon as bookings open."))
          }
        }
    }
  }

  // ─── POST /api/waitlist/unsubscribe ────────────────────────────────────────

  def unsubscribe: Action[JsValue] = (Action(parse.json) andThen rateLimitAction("waitlistUnsubscribe")).async { implicit request =>
    request.body.validate[UnsubscribeWaitlistRequest] match {
      case JsError(errors) =>
        Future.successful(BadRequest(validationError(errors)))

      case JsSuccess(req, _) if req.token.trim.isEmpty =>
        Future.successful(BadRequest(apiError("BAD_REQUEST", "token is required.")))

      case JsSuccess(req, _) =>
        waitlistRepository.deleteByToken(req.token.trim)
          .map(_ => Ok(Json.obj("message" -> "You've been removed from the waitlist.")))
    }
  }

  // ─── GET /api/admin/waitlist ───────────────────────────────────────────────

  def adminList: Action[AnyContent] = authAction.async { implicit request =>
    request.requireAdmin {
      for {
        total   <- waitlistRepository.count()
        entries <- waitlistRepository.listRecent(MaxAdminRows)
      } yield Ok(Json.obj(
        "total"       -> total,
        "byCity"      -> breakdown(entries.flatMap(_.city)),
        "byProcedure" -> breakdown(entries.flatMap(_.procedureInterest)),
        "items"       -> entries.map(e => Json.obj(
          "id"                -> e.id,
          "email"             -> e.email,
          "procedureInterest" -> e.procedureInterest,
          "city"              -> e.city,
          "createdAt"         -> e.createdAt
        ))
      ))
    }
  }

  // ─── Helpers ───────────────────────────────────────────────────────────────

  private def clean(value: Option[String]): Option[String] =
    value.map(_.trim).filter(_.nonEmpty)

  private def newToken(): String = {
    val bytes = new Array[Byte](24)
    random.nextBytes(bytes)
    Base64.getUrlEncoder.withoutPadding.encodeToString(bytes)
  }

  /** Counts per label, case-insensitively, most common first. */
  private def breakdown(labels: List[String]): List[JsObject] =
    labels
      .groupBy(_.trim.toLowerCase)
      .toList
      .map { case (_, group) => (group.head.trim, group.size) }
      .sortBy { case (label, count) => (-count, label) }
      .map { case (label, count) => Json.obj("label" -> label, "count" -> count) }

  private def apiError(code: String, message: String): JsValue =
    Json.toJson(ApiError(code, message))

  private def validationError(errors: scala.collection.Seq[(JsPath, scala.collection.Seq[JsonValidationError])]): JsValue =
    Json.obj(
      "code"    -> "VALIDATION_ERROR",
      "message" -> "Request body is invalid.",
      "details" -> JsError.toJson(JsError(errors))
    )
}
