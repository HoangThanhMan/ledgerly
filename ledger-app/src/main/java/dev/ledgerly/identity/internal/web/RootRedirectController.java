package dev.ledgerly.identity.internal.web;

import dev.ledgerly.shared.runtime.AppRole;
import dev.ledgerly.shared.runtime.RunsIn;
import io.swagger.v3.oas.annotations.Hidden;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The API has no pages: its root address sends a visitor to the API document, where every operation can be tried. */
@Hidden
@RunsIn(AppRole.API)
@RestController
class RootRedirectController {

    @GetMapping("/")
    ResponseEntity<Void> root() {
        return ResponseEntity.status(302)
                .location(URI.create("/swagger-ui.html"))
                .build();
    }
}
