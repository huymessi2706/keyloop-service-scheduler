package com.keyloop.scheduler.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.servers.Server;

/**
 * The OpenAPI document is generated from the code, so it cannot drift from the implementation. A contract test
 * compares it with the committed {@code docs/openapi.yaml}.
 */
@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI schedulerOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Keyloop Service Scheduler API")
                        .version("v1")
                        .description("""
                                Books a service bay and a qualified technician for a vehicle, and never double books.

                                * Every response is an `ApiResponse` envelope: `success`, then `data` or `error`, and `meta`.
                                * Times carry an offset. Dates are the dealership's local date.
                                * `POST /appointments` needs an `Idempotency-Key`; repeating the same request is safe.
                                """))
                // a fixed server, so the generated document does not depend on how the request reached the application
                .addServersItem(new Server().url("http://localhost:8080").description("Local"));
    }
}
