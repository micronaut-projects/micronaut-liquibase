package example;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.jdbc.DataSourceResolver;
import io.micronaut.liquibase.LiquibaseConfigurationProperties;
import io.micronaut.liquibase.LiquibaseMigrator;
import jakarta.inject.Singleton;
import liquibase.resource.ResourceAccessor;

import javax.sql.DataSource;

@Singleton
@Requires(property = "spec.name", value = "JavaMigrator")
public class JavaMigrator extends LiquibaseMigrator {

    public JavaMigrator(ApplicationContext context, ResourceAccessor resourceAccessor,
                        DataSourceResolver dataSourceResolver) {
        super(context, resourceAccessor, dataSourceResolver);
    }

    @Override
    public DataSource onCreated(BeanCreatedEvent<DataSource> event) {
        DataSource dataSource = event.getBean();
        run(getApplicationContext().getBean(LiquibaseConfigurationProperties.class),
            getDataSourceResolver().resolve(dataSource));
        return dataSource;
    }
}
