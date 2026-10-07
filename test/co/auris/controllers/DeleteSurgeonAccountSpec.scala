// ─── test/co/auris/controllers/DeleteSurgeonAccountSpec.scala ────────────────
//
// Full-stack integration tests for DELETE /api/surgeons/account.

package co.auris.controllers

import co.auris.models.ConsultationType
import co.auris.repositories.{BookingRepository, SurgeonRepository, UserRepository}
import co.auris.support.PlayIntegrationSpec
import org.scalatest.matchers.must.Matchers
import org.scalatest.wordspec.AnyWordSpec
import play.api.libs.json.Json
import play.api.test.Helpers._
import play.api.test.FakeRequest

import java.time.{OffsetDateTime, ZoneOffset}
import java.util.UUID
import scala.concurrent.duration.DurationInt
import scala.concurrent.{Await, Future}

class DeleteSurgeonAccountSpec extends AnyWordSpec with Matchers with PlayIntegrationSpec {

  private def signUp(email: String, role: String, password: String = "password123"): String = {
    val res = route(app, FakeRequest(POST, "/api/auth/sign-up")
      .withJsonBody(Json.obj("email" -> email, "password" -> password, "role" -> role))).get
    status(res) mustBe CREATED
    (contentAsJson(res) \ "accessToken").as[String]
  }

  private def ownId(accessToken: String, path: String): UUID = {
    val res = route(app, FakeRequest(GET, path).withHeaders("Authorization" -> s"Bearer $accessToken")).get
    status(res) mustBe OK
    UUID.fromString((contentAsJson(res) \ "id").as[String])
  }

  private def await[T](f: Future[T]): T = Await.result(f, 10.seconds)

  private def deleteAccount(token: String, password: String) =
    route(app, FakeRequest(DELETE, "/api/surgeons/account")
      .withHeaders("Authorization" -> s"Bearer $token")
      .withJsonBody(Json.obj("password" -> password))).get

  "DELETE /api/surgeons/account" should {
    "deactivate the account, anonymize the profile, and block future sign-in" in {
      val token = signUp("delete-surgeon1@example.com", "surgeon", "correctPass123")
      val surgeonId = ownId(token, "/api/surgeons/dashboard")

      val res = deleteAccount(token, "correctPass123")
      status(res) mustBe OK

      val surgeonRepository = app.injector.instanceOf[SurgeonRepository]
      val profile = await(surgeonRepository.findById(surgeonId)).get
      profile.firstName mustBe "Deleted"
      profile.lastName mustBe ""
      profile.gmcNumber mustBe ""
      profile.profileLive mustBe false

      val signInRes = route(app, FakeRequest(POST, "/api/auth/sign-in")
        .withJsonBody(Json.obj("email" -> "delete-surgeon1@example.com", "password" -> "correctPass123"))).get
      status(signInRes) mustBe UNAUTHORIZED
      (contentAsJson(signInRes) \ "code").as[String] mustBe "INVALID_CREDENTIALS"
    }

    "free up the email for a fresh sign-up" in {
      val token = signUp("delete-surgeon2@example.com", "surgeon", "correctPass123")
      status(deleteAccount(token, "correctPass123")) mustBe OK

      val resignupRes = route(app, FakeRequest(POST, "/api/auth/sign-up")
        .withJsonBody(Json.obj("email" -> "delete-surgeon2@example.com", "password" -> "newPass123", "role" -> "surgeon"))).get

      status(resignupRes) mustBe CREATED
    }

    "revoke existing sessions" in {
      val signUpRes = route(app, FakeRequest(POST, "/api/auth/sign-up")
        .withJsonBody(Json.obj("email" -> "delete-surgeon3@example.com", "password" -> "correctPass123", "role" -> "surgeon"))).get
      val accessToken = (contentAsJson(signUpRes) \ "accessToken").as[String]
      val refreshToken = (contentAsJson(signUpRes) \ "refreshToken").as[String]

      status(deleteAccount(accessToken, "correctPass123")) mustBe OK

      val refreshRes = route(app, FakeRequest(POST, "/api/auth/refresh")
        .withJsonBody(Json.obj("refreshToken" -> refreshToken))).get
      status(refreshRes) mustBe UNAUTHORIZED
    }

    "cancel future active bookings on behalf of the surgeon" in {
      val surgeonToken = signUp("delete-surgeon4@example.com", "surgeon", "correctPass123")
      val surgeonId = ownId(surgeonToken, "/api/surgeons/dashboard")
      val patientToken = signUp("delete-patient-for-surgeon4@example.com", "patient")
      val patientId = ownId(patientToken, "/api/patients/dashboard")

      val bookingRepository = app.injector.instanceOf[BookingRepository]
      val booking = await(bookingRepository.createBooking(
        enquiryId        = None,
        patientId        = patientId,
        surgeonId        = surgeonId,
        consultationType = ConsultationType.Virtual,
        scheduledAt      = OffsetDateTime.now(ZoneOffset.UTC).plusDays(7),
        durationMinutes  = 60,
        fee              = BigDecimal(100)
      ))

      status(deleteAccount(surgeonToken, "correctPass123")) mustBe OK

      val updated = await(bookingRepository.findBookingById(booking.id)).get
      updated.status.entryName mustBe "cancelled_by_surgeon"
    }

    "reject an incorrect password" in {
      val token = signUp("delete-surgeon5@example.com", "surgeon", "correctPass123")

      val res = deleteAccount(token, "wrongPassword")

      status(res) mustBe UNAUTHORIZED
      val userRepository = app.injector.instanceOf[UserRepository]
      val stillActive = await(userRepository.findByEmail("delete-surgeon5@example.com")).get
      stillActive.isActive mustBe true
    }

    "reject a patient calling the surgeon deletion endpoint" in {
      val token = signUp("delete-patient-reject@example.com", "patient", "correctPass123")

      val res = deleteAccount(token, "correctPass123")

      status(res) mustBe FORBIDDEN
    }

    "reject requests with no Authorization header" in {
      val res = route(app, FakeRequest(DELETE, "/api/surgeons/account")
        .withJsonBody(Json.obj("password" -> "whatever"))).get

      status(res) mustBe UNAUTHORIZED
    }

    "reject a missing password" in {
      val token = signUp("delete-surgeon6@example.com", "surgeon")

      val res = route(app, FakeRequest(DELETE, "/api/surgeons/account")
        .withHeaders("Authorization" -> s"Bearer $token")
        .withJsonBody(Json.obj())).get

      status(res) mustBe BAD_REQUEST
    }
  }
}
