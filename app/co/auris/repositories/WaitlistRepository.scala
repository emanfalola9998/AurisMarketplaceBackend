// ─── app/co/auris/repositories/WaitlistRepository.scala ──────────────────────

package co.auris.repositories

import co.auris.db.AurisPostgresProfile.api._
import co.auris.db.WaitlistEntries
import co.auris.models.WaitlistEntry
import org.postgresql.util.PSQLException
import play.api.db.slick.{DatabaseConfigProvider, HasDatabaseConfigProvider}
import slick.jdbc.JdbcProfile

import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class WaitlistRepository @Inject() (
                                     protected val dbConfigProvider: DatabaseConfigProvider
                                   )(implicit ec: ExecutionContext)
  extends HasDatabaseConfigProvider[JdbcProfile] {

  private val UniqueViolation = "23505"

  /** Returns false (without inserting) when the email is already on the list. */
  def insertIfAbsent(entry: WaitlistEntry): Future[Boolean] =
    db.run(WaitlistEntries += entry)
      .map(_ => true)
      .recover { case e: PSQLException if e.getSQLState == UniqueViolation => false }

  def deleteByToken(token: String): Future[Int] =
    db.run(WaitlistEntries.filter(_.unsubscribeToken === token).delete)

  def count(): Future[Int] =
    db.run(WaitlistEntries.length.result)

  def listRecent(limit: Int): Future[List[WaitlistEntry]] =
    db.run(WaitlistEntries.sortBy(_.createdAt.desc).take(limit).result).map(_.toList)
}
