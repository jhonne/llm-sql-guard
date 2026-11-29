package io.github.jhonne.llmsqlguard.spring;

import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import io.github.jhonne.llmsqlguard.SqlGuard;
import io.github.jhonne.llmsqlguard.SqlValidator;
import io.github.jhonne.llmsqlguard.jdbc.ExecutorOptions;
import io.github.jhonne.llmsqlguard.jdbc.GuardedExecutor;

/**
 * Creates a {@link SqlGuard} from {@code llm-sql-guard.*} and, when a DataSource exists, a
 * {@link GuardedExecutor}. If a DataSource bean named {@value #DATA_SOURCE_BEAN} exists, the executor
 * uses it; point it at a database role that can only read the allowed tables.
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"})
@EnableConfigurationProperties(LlmSqlGuardProperties.class)
public class LlmSqlGuardAutoConfiguration {

    /** Name of an optional dedicated DataSource for guarded queries. */
    public static final String DATA_SOURCE_BEAN = "llmSqlGuardDataSource";

    @Bean
    @ConditionalOnMissingBean(SqlValidator.class)
    public SqlGuard sqlGuard(LlmSqlGuardProperties properties) {
        SqlGuard.Builder builder = SqlGuard.builder()
                .allowedTables(properties.getAllowedTables())
                .scopedTables(properties.getScopedTables())
                .scopeColumn(properties.getScopeColumn())
                .blockFunctions(properties.getBlockedFunctions())
                .defaultSchema(properties.getDefaultSchema())
                // One row more than the executor returns, so it can tell whether the result was cut.
                .maxRows(properties.getMaxRows() + 1)
                .maxSqlLength(properties.getMaxSqlLength());
        properties.getAllowedColumns().forEach(builder::allowedColumns);
        return builder.build();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean({DataSource.class, SqlValidator.class})
    public GuardedExecutor guardedExecutor(@Qualifier(DATA_SOURCE_BEAN) ObjectProvider<DataSource> dedicated,
                                           ObjectProvider<DataSource> dataSources,
                                           SqlValidator validator,
                                           LlmSqlGuardProperties properties) {
        DataSource dataSource = dedicated.getIfAvailable(dataSources::getObject);
        ExecutorOptions options = new ExecutorOptions(properties.getMaxRows(), properties.getStatementTimeout(),
                properties.getFetchSize(), properties.getDefaultSchema());
        return new GuardedExecutor(dataSource, validator, options);
    }
}
