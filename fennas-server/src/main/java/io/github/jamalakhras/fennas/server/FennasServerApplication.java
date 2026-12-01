package io.github.jamalakhras.fennas.server;

import io.github.jamalakhras.fennas.server.cli.Commands;
import java.security.SecureRandom;
import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class FennasServerApplication {

    public static void main(String[] args) {
        if (Commands.isCommand(args)) {
            System.exit(new Commands(System.out, System.err, new SecureRandom(), System::getenv).run(List.of(args)));
        }
        SpringApplication.run(FennasServerApplication.class, args);
    }
}
