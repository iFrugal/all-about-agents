package com.lazydevs.agents.server;

import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point. {@code agents serve} starts the HTTP API; every other command runs the CLI and exits with
 * the command's exit code (0 pass, 1 gate blocked or drift alert, 2 usage or config error).
 */
@SpringBootApplication
public class AllAboutAgentsApplication {

    public static void main(String[] args) {
        boolean serve = args.length > 0 && args[0].equals("serve");
        if (serve) {
            // The server creates its beans eagerly so the canary scheduler starts; the CLI stays lazy and fast.
            System.setProperty("spring.main.lazy-initialization", "false");
        }
        SpringApplication app = new SpringApplication(AllAboutAgentsApplication.class);
        app.setBannerMode(Banner.Mode.OFF);
        app.setWebApplicationType(serve ? WebApplicationType.SERVLET : WebApplicationType.NONE);
        var ctx = app.run(args);
        if (!serve) {
            System.exit(SpringApplication.exit(ctx));
        }
    }
}
