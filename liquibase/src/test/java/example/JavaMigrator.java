package example;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.core.naming.NameResolver;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.jdbc.DataSourceResolver;
import io.micronaut.liquibase.LiquibaseConfigurationProperties;
import io.micronaut.liquibase.LiquibaseMigrator;
import jakarta.inject.Singleton;
import liquibase.resource.ResourceAccessor;

import javax.sql.DataSource;

@Requires(property = "spec.name", value = "JavaMigrator")
// tag::migrator[]
@Singleton
@Replaces(LiquibaseMigrator.class)
public class JavaMigrator extends LiquibaseMigrator {

    public JavaMigrator(ApplicationContext context, ResourceAccessor resourceAccessor,
                        DataSourceResolver dataSourceResolver) {
        super(context, resourceAccessor, dataSourceResolver);
    }

    @Override
    public DataSource onCreated(BeanCreatedEvent<DataSource> event) {
        DataSource dataSource = event.getBean();
        if (event.getBeanDefinition() instanceof NameResolver resolver) {
            resolver.resolveName()
                .filter("default"::equals)
                .flatMap(name -> getApplicationContext().findBean(
                    LiquibaseConfigurationProperties.class, Qualifiers.byName(name)))
                .ifPresent(config -> run(config, getDataSourceResolver().resolve(dataSource)));
        }
        return dataSource;
    }
}
// end::migrator[]
