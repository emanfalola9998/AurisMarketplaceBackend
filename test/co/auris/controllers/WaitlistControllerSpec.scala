// ─── test/co/auris/controllers/WaitlistControllerSpec.scala ──────────────────
//
// Full-stack integration tests for the pre-launch waitlist: real routing,
// real Postgres (auris_test). NotificationService is mocked so we can assert
// the confirmation email is sent (once) without touching a mailer.

package co.auris.controllers

import co.auris.models.UserRole
import co.auris.repositories.{UserRepository, WaitlistRepository}
import co.auris.services.NotificationService
import co.auris.support.PlayIntegrationSpec
import org.mindrot.jbcrypt.BCrypt
import org.mockito.{ArgumentMatchersSugar, MockitoSugar}
import org.scalatest.matchers.must.Matchers
import org.scalatest.wordspec.AnyWordSpec
import play.api.Application
import play.api.inject.bind
import play.api.inject.guice.GuiceApplicationBuilder
import play.api.libs.json.{JsValue, Json}
import play.api.test.Helpers._
import play.api.test.FakeRequest

import scala.concurrent.duration.DurationInt
import scala.concurrent.{Await, Future}

class WaitlistControllerSpec extends AnyWordSpec
  with Matchers
  with PlayIntegrationSpec
  with MockitoSugar
  with ArgumentMatchersSugar {

  private val notificationService: NotificationService = mock[NotificationService]

  override def fakeApplication(): Application =
    new GuiceApplicationBuilder()
      .overrides(bind[NotificationService].toInstance(notificationService))
      .build()

  override def beforeEach(): Unit = {
    super.beforeEach()
    reset(notificationService)
    when(notificationService.sendWaitlistConfirmation(any[String], any[String])).thenReturn(Future.successful(()))
    ()
  }

  private def await[T](f: Future[T]): T = Await.result(f, 10.seconds)
  private def repo = app.injector.instanceOf[WaitlistRepository]

  private def join(body: JsValue) =
    route(app, FakeRequest(POST, "/api/waitlist").withJsonBody(body)).get

  private def joinBody(email: String, procedure: Option[String] = None, city: Option[String] = None, consent: Boolean = true): JsValue =
    Json.obj(
      "email"             -> email,
      "procedureInterest" -> procedure,
      "city"              -> city,
      "consent"           -> consent
    )

  private def adminToken(): String = {
    val users = app.injector.instanceOf[UserRepository]
    await(users.create("waitlist-admin@example.com", BCrypt.hashpw("password123", BCrypt.gensalt(4)), UserRole.Admin))
    val res = route(app, FakeRequest(POST, "/api/auth/sign-in")
      .withJsonBody(Json.obj("email" -> "waitlist-admin@example.com", "password" -> "password123"))).get
    status(res) mustBe OK
    (contentAsJson(res) \ "accessToken").as[String]
  }

  "POST /api/waitlist" should {
    "store a lowercased entry and send a confirmation email with its unsubscribe token" in {
      val res = join(joinBody("  Charlotte@Example.com ", Some("Rhinoplasty"), Some("Manchester")))

      status(res) mustBe OK
      val entries = await(repo.listRecent(10))
      entries must have size 1
      entries.head.email mustBe "charlotte@example.com"
      entries.head.procedureInterest mustBe Some("Rhinoplasty")
      entries.head.city mustBe Some("Manchester")
      verify(notificationService, times(1))
        .sendWaitlistConfirmation("charlotte@example.com", entries.head.unsubscribeToken)
    }

    "accept a signup with no procedure or city" in {
      status(join(joinBody("minimal@example.com"))) mustBe OK
      val entry = await(repo.listRecent(10)).head
      entry.procedureInterest mustBe None
      entry.city mustBe None
    }

    "treat a repeat signup as success without adding a row or re-sending the email" in {
      status(join(joinBody("repeat@example.com"))) mustBe OK
      status(join(joinBody("REPEAT@example.com"))) mustBe OK

      await(repo.count()) mustBe 1
      verify(notificationService, times(1)).sendWaitlistConfirmation(any[String], any[String])
    }

    "reject a signup without consent" in {
      val res = join(joinBody("noconsent@example.com", consent = false))

      status(res) mustBe BAD_REQUEST
      (contentAsJson(res) \ "code").as[String] mustBe "CONSENT_REQUIRED"
      await(repo.count()) mustBe 0
      verify(notificationService, never).sendWaitlistConfirmation(any[String], any[String])
    }

    "reject an invalid email address" in {
      val res = join(joinBody("not-an-email"))

      status(res) mustBe BAD_REQUEST
      (contentAsJson(res) \ "code").as[String] mustBe "INVALID_EMAIL"
      await(repo.count()) mustBe 0
    }

    "reject a missing consent field as a validation error" in {
      val res = join(Json.obj("email" -> "missing@example.com"))
      status(res) mustBe BAD_REQUEST
    }

    "still succeed if the confirmation email fails to send" in {
      when(notificationService.sendWaitlistConfirmation(any[String], any[String]))
        .thenReturn(Future.failed(new RuntimeException("smtp down")))

      status(join(joinBody("smtpfail@example.com"))) mustBe OK
      await(repo.count()) mustBe 1
    }
  }

  "POST /api/waitlist/unsubscribe" should {
    "remove the entry that owns the token" in {
      join(joinBody("leaving@example.com"))
      join(joinBody("staying@example.com"))
      val leaving = await(repo.listRecent(10)).find(_.email == "leaving@example.com").get

      val res = route(app, FakeRequest(POST, "/api/waitlist/unsubscribe")
        .withJsonBody(Json.obj("token" -> leaving.unsubscribeToken))).get

      status(res) mustBe OK
      await(repo.listRecent(10)).map(_.email) mustBe List("staying@example.com")
    }

    "return success for an unknown token without revealing that it was unknown" in {
      join(joinBody("still-here@example.com"))

      val res = route(app, FakeRequest(POST, "/api/waitlist/unsubscribe")
        .withJsonBody(Json.obj("token" -> "does-not-exist"))).get

      status(res) mustBe OK
      await(repo.count()) mustBe 1
    }

    "reject an empty token" in {
      val res = route(app, FakeRequest(POST, "/api/waitlist/unsubscribe")
        .withJsonBody(Json.obj("token" -> "  "))).get
      status(res) mustBe BAD_REQUEST
    }
  }

  "GET /api/admin/waitlist" should {
    "reject requests with no Authorization header" in {
      status(route(app, FakeRequest(GET, "/api/admin/waitlist")).get) mustBe UNAUTHORIZED
    }

    "reject a patient" in {
      val signUp = route(app, FakeRequest(POST, "/api/auth/sign-up")
        .withJsonBody(Json.obj("email" -> "waitlist-patient@example.com", "password" -> "password123", "role" -> "patient"))).get
      val token = (contentAsJson(signUp) \ "accessToken").as[String]

      val res = route(app, FakeRequest(GET, "/api/admin/waitlist")
        .withHeaders("Authorization" -> s"Bearer $token")).get
      status(res) mustBe FORBIDDEN
    }

    "return the total, a demand breakdown by city and procedure, and the entries" in {
      join(joinBody("a@example.com", Some("Rhinoplasty"), Some("Manchester")))
      join(joinBody("b@example.com", Some("rhinoplasty"), Some("manchester")))
      join(joinBody("c@example.com", Some("Facelift"), Some("London")))
      join(joinBody("d@example.com"))

      val res = route(app, FakeRequest(GET, "/api/admin/waitlist")
        .withHeaders("Authorization" -> s"Bearer ${adminToken()}")).get

      status(res) mustBe OK
      val body = contentAsJson(res)
      (body \ "total").as[Int] mustBe 4
      (body \ "items").as[List[JsValue]] must have size 4
      (body \ "byCity").as[List[JsValue]].map(j => ((j \ "label").as[String].toLowerCase, (j \ "count").as[Int])) mustBe
        List(("manchester", 2), ("london", 1))
      (body \ "byProcedure").as[List[JsValue]].map(j => ((j \ "label").as[String].toLowerCase, (j \ "count").as[Int])) mustBe
        List(("rhinoplasty", 2), ("facelift", 1))
      (body \ "items").as[List[JsValue]].foreach(item => (item \ "unsubscribeToken").toOption mustBe None)
    }
  }

  "GET /api/config" should {
    "report whether bookings are open without requiring authentication" in {
      val res = route(app, FakeRequest(GET, "/api/config")).get
      status(res) mustBe OK
      (contentAsJson(res) \ "bookingsOpen").as[Boolean] mustBe true
    }
  }
}
