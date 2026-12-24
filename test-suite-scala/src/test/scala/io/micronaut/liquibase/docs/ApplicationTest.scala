package io.micronaut.liquibase.docs

import org.junit.jupiter.api.Assertions.{assertEquals, assertFalse, assertTrue}
import org.junit.jupiter.api.Test
import org.slf4j.bridge.SLF4JBridgeHandler

import java.sql.DriverManager
import scala.util.Using

class ApplicationTest:

  @Test
  def theApplicationBridgesJulToSlf4jAndRunsTheMigrations(): Unit =
    assertFalse(SLF4JBridgeHandler.isInstalled)

    Application.main(Array.empty)

    assertTrue(SLF4JBridgeHandler.isInstalled)

    // the Liquibase migrations of application.yml ran against the in-memory database
    Using.Manager { use =>
      val connection = use(DriverManager.getConnection("jdbc:h2:mem:liquibaseDocsDb;DB_CLOSE_DELAY=-1", "sa", ""))
      val statement = use(connection.createStatement())
      val resultSet =
        use(statement.executeQuery("select count(*) from DATABASECHANGELOG where EXECTYPE = 'EXECUTED'"))
      assertTrue(resultSet.next())
      assertEquals(2, resultSet.getInt(1))
    }.get
