package example

import groovy.sql.Sql
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.jdbc.DataSourceResolver
import io.micronaut.liquibase.LiquibaseConfigurationProperties
import io.micronaut.liquibase.LiquibaseMigrator
import io.micronaut.scheduling.TaskExecutors
import jakarta.inject.Singleton
import liquibase.resource.ResourceAccessor
import spock.lang.Specification

import javax.sql.DataSource
import java.sql.DriverManager
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class CustomLiquibaseMigratorSpec extends Specification {

    void '#type.simpleName can run migrations from outside the Liquibase package'() {
        when:
        def context = ApplicationContext.run([
            'spec.name': type.simpleName,
            'datasources.default.url': 'jdbc:h2:mem:' + type.simpleName,
            'datasources.default.username': 'sa',
            'datasources.default.password': ''
        ], 'custom-migrator')
        def sql = new Sql(context.getBean(DataSource))

        then:
        type.isInstance(context.getBean(LiquibaseMigrator))
        sql.firstRow('select count(*) from books')[0] == 2

        cleanup:
        sql?.close()
        context?.close()

        where:
        type << [JavaMigrator, GroovyMigrator]
    }

    void '#type.simpleName runs async migrations on the IO executor'() {
        given:
        def context = ApplicationContext.run([
            'spec.name': type.simpleName,
            'micronaut.executors.io.type': 'fixed',
            'micronaut.executors.io.n-threads': 1,
            'liquibase.datasources.default.async': true,
            'liquibase.datasources.default.change-log': 'classpath:db/liquibase-changelog.xml'
        ])
        def migrator = context.getBean(type)
        def config = context.getBean(LiquibaseConfigurationProperties)
        def io = context.getBean(ExecutorService, Qualifiers.byName(TaskExecutors.IO))
        def url = 'jdbc:h2:mem:async' + type.simpleName
        def sql = Sql.newInstance(url)
        def migrationThread = new AtomicReference<Thread>()
        def dataSource = Stub(DataSource) {
            getConnection() >> {
                migrationThread.set(Thread.currentThread())
                DriverManager.getConnection(url)
            }
        }

        when:
        migrator.run(config, dataSource)
        // With one IO worker, this task runs after the migration has finished.
        def ioThread = io.submit({ Thread.currentThread() } as Callable<Thread>).get(10, TimeUnit.SECONDS)

        then:
        migrationThread.get() == ioThread
        sql.firstRow('select count(*) from books')[0] == 2

        cleanup:
        sql?.close()
        context?.close()

        where:
        type << [JavaMigrator, GroovyMigrator]
    }

    @Singleton
    @Replaces(LiquibaseMigrator)
    @Requires(property = 'spec.name', value = 'GroovyMigrator')
    static class GroovyMigrator extends LiquibaseMigrator {
        GroovyMigrator(ApplicationContext context, ResourceAccessor resourceAccessor,
                       DataSourceResolver dataSourceResolver) {
            super(context, resourceAccessor, dataSourceResolver)
        }

        @Override
        DataSource onCreated(BeanCreatedEvent<DataSource> event) {
            DataSource dataSource = event.bean
            run(this.applicationContext.getBean(LiquibaseConfigurationProperties),
                this.dataSourceResolver.resolve(dataSource))
            return dataSource
        }
    }
}
