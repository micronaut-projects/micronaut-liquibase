package example

import groovy.sql.Sql
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.jdbc.DataSourceResolver
import io.micronaut.liquibase.LiquibaseConfigurationProperties
import io.micronaut.liquibase.LiquibaseMigrator
import jakarta.inject.Singleton
import liquibase.resource.ResourceAccessor
import spock.lang.Specification

import javax.sql.DataSource

class CustomLiquibaseMigratorSpec extends Specification {

    void '#type.simpleName can run migrations from outside the Liquibase package'() {
        when:
        def context = ApplicationContext.run([
            'spec.name': type.simpleName,
            'datasources.default.url': 'jdbc:h2:mem:' + type.simpleName,
            'datasources.default.username': 'sa',
            'datasources.default.password': '',
            'liquibase.datasources.default.enabled': false,
            'liquibase.datasources.default.change-log': 'classpath:db/liquibase-changelog.xml'
        ])
        def sql = new Sql(context.getBean(DataSource))

        then:
        sql.firstRow('select count(*) from books')[0] == 2

        cleanup:
        sql?.close()
        context?.close()

        where:
        type << [JavaMigrator, GroovyMigrator]
    }

    @Singleton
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
