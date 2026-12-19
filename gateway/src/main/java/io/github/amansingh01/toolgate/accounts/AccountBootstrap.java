package io.github.amansingh01.toolgate.accounts;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Makes sure someone can sign in: creates the bootstrap admin on a fresh database, and refuses to
 * start when there are no accounts and no bootstrap token to make one.
 */
@Component
@org.springframework.core.annotation.Order(0)
class AccountBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AccountBootstrap.class);

    private final AccountService accounts;
    private final ToolgateProperties properties;
    private final Environment environment;

    AccountBootstrap(AccountService accounts, ToolgateProperties properties, Environment environment) {
        this.accounts = accounts;
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (String legacy : new String[] {"TOOLGATE_ADMIN_KEY", "TOOLGATE_APPROVER_KEY"}) {
            if (environment.getProperty(legacy) != null) {
                log.warn("{} is no longer used: toolgate 0.3 has a personal account for each person. "
                        + "Set TOOLGATE_BOOTSTRAP_TOKEN for the first admin and create the others with POST /admin/accounts.", legacy);
            }
        }
        var auth = properties.auth();
        if (auth.bootstrapToken() != null) {
            if (accounts.bootstrapAdmin(auth.bootstrapUsername(), auth.bootstrapToken())) {
                log.info("created the bootstrap admin account '{}'; issue it a new token with POST /admin/me/token "
                        + "and remove TOOLGATE_BOOTSTRAP_TOKEN", auth.bootstrapUsername());
            }
        } else if (!accounts.anyAccounts()) {
            throw new IllegalStateException("toolgate has no accounts yet, so nobody could use the admin API. "
                    + "Set TOOLGATE_BOOTSTRAP_TOKEN to create the first admin, for example: "
                    + "export TOOLGATE_BOOTSTRAP_TOKEN=tg_$(openssl rand -hex 24)");
        }
    }
}
