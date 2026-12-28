package io.micronaut.liquibase

import groovy.sql.Sql
import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.Environment
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.scheduling.TaskExecutors
import spock.lang.Specification
import spock.lang.Timeout

import javax.sql.DataSource
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class LiquibaseAsyncSpec extends Specification {

    @Timeout(value = 1, unit = TimeUnit.MINUTES)
    void "the datasource is available before the asynchronous migration completes"() {
        given:
        def changeLog = 'classpath:db/liquibase-changelog.xml'
        def release = new CountDownLatch(1)
        def context = ApplicationContext.builder([
            'datasources.default.url'                 : 'jdbc:h2:mem:' + UUID.randomUUID(),
            'datasources.default.username'            : 'sa',
            'datasources.default.password'            : '',
            'datasources.default.driverClassName'     : 'org.h2.Driver',
            'liquibase.datasources.default.async'     : true,
            'liquibase.datasources.default.dropFirst' : true,
            'liquibase.datasources.default.change-log': changeLog
        ], Environment.TEST).build()
        // Startup can create the datasource, so block the IO worker before starting the context.
        def io = Executors.newSingleThreadExecutor()
        context.registerSingleton(ExecutorService, io, Qualifiers.byName(TaskExecutors.IO))
        def blocker = io.submit({ release.await() } as Runnable)

        when:
        context.start()
        def sql = new Sql(context.getBean(DataSource))

        then:
        context.getBean(LiquibaseConfigurationProperties).changeLog == changeLog
        sql.firstRow("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = 'BOOKS'") == null
        !blocker.isDone()

        when:
        release.countDown()
        // The query runs on the same worker after the queued migration finishes.
        def books = io.submit({ sql.rows('SELECT name FROM books ORDER BY id')*.name } as Callable)

        then:
        books.get() == ['Building Microservice', 'Release it']

        cleanup:
        release.countDown()
        sql?.close()
        context?.close()
        io?.shutdownNow()
    }
}
