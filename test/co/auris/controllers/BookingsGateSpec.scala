// ─── test/co/auris/controllers/BookingsGateSpec.scala ────────────────────────
//
// While auris.features.bookingsOpen is false (the production default until
// launch), patients can still sign up and browse, but creating a booking or
// an enquiry is refused. application.test.conf sets the flag to true for the
// rest of the suite; this spec turns it back off.

package co.auris.controllers

import co.auris.support.PlayIntegrationSpec
import org.scalatest.matchers.must.Matchers
import org.scalatest.wordspec.AnyWordSpec
import play.api.Application
import play.api.inject.guice.GuiceApplicationBuilder
import play.api.libs.json.Json
import play.api.test.Helpers._
import play.api.test.FakeRequest

import java.util.UUID

class BookingsGateSpec extends AnyWordSpec with Matchers with PlayIntegrationSpec {

  override def fakeApplication(): Application =
    new GuiceApplicationBuilder()
      .configure("auris.features.bookingsOpen" -> false)
      .build()

  private def patientToken(email: String): String = {
    val res = route(app, FakeRequest(POST, "/api/auth/sign-up")
      .withJsonBody(Json.obj("email" -> email, "password" -> "password123", "role" -> "patient"))).get
    status(res) mustBe CREATED
    (contentAsJson(res) \ "accessToken").as[String]
  }

  "with bookings closed" should {
    "still let a patient sign up and load their dashboard" in {
      val token = patientToken("gated-patient@example.com")
      val res = route(app, FakeRequest(GET, "/api/patients/dashboard")
        .withHeaders("Authorization" -> s"Bearer $token")).get
      status(res) mustBe OK
    }

    "refuse to create a booking" in {
      val token = patientToken("gated-booking@example.com")
      val res = route(app, FakeRequest(POST, "/api/bookings")
        .withHeaders("Authorization" -> s"Bearer $token")
        .withJsonBody(Json.obj("surgeonId" -> UUID.randomUUID().toString, "scheduledAt" -> "2030-01-01T10:00:00+00:00"))).get

      status(res) mustBe FORBIDDEN
      (contentAsJson(res) \ "code").as[String] mustBe "BOOKINGS_NOT_OPEN"
    }

    "refuse to create an enquiry" in {
      val token = patientToken("gated-enquiry@example.com")
      val res = route(app, FakeRequest(POST, "/api/enquiries")
        .withHeaders("Authorization" -> s"Bearer $token")
        .withJsonBody(Json.obj("surgeonId" -> UUID.randomUUID().toString))).get

      status(res) mustBe FORBIDDEN
      (contentAsJson(res) \ "code").as[String] mustBe "BOOKINGS_NOT_OPEN"
    }

    "report bookingsOpen = false from the public config endpoint" in {
      val res = route(app, FakeRequest(GET, "/api/config")).get
      status(res) mustBe OK
      (contentAsJson(res) \ "bookingsOpen").as[Boolean] mustBe false
    }
  }
}
