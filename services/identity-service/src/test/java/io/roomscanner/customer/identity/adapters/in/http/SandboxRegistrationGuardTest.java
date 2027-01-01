package io.roomscanner.customer.identity.adapters.in.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

class SandboxRegistrationGuardTest {
  private static final String KEY = "a".repeat(64);

  @RestController
  static class Probe {
    @PostMapping({"/auth/registrations", "/auth/activations/resend", "/auth/password-resets"})
    String ok() {
      return "ok";
    }
  }

  @Test
  void onlyTheOperatorMayRequestSandboxMail() throws Exception {
    var mvc =
        MockMvcBuilders.standaloneSetup(new Probe())
            .addInterceptors(new SandboxRegistrationGuard(KEY))
            .build();
    for (String path :
        new String[] {"/auth/registrations", "/auth/activations/resend", "/auth/password-resets"}) {
      mvc.perform(post(path)).andExpect(status().isNotFound());
      mvc.perform(post(path).header("X-RoomScanner-Sandbox", "b".repeat(64)))
          .andExpect(status().isNotFound());
      mvc.perform(post(path).header("X-RoomScanner-Sandbox", KEY, KEY))
          .andExpect(status().isNotFound());
      mvc.perform(post(path).header("X-RoomScanner-Sandbox", KEY)).andExpect(status().isOk());
    }
  }

  @Test
  void registersTheGuardWithSpringMvc() {
    var registry =
        new InterceptorRegistry() {
          int count() {
            return getInterceptors().size();
          }
        };
    new SandboxRegistrationGuard(KEY).addInterceptors(registry);
    assertThat(registry.count()).isEqualTo(1);
  }

  @Test
  void refusesMissingOrWeakOperatorKeys() {
    assertThatIllegalArgumentException().isThrownBy(() -> new SandboxRegistrationGuard(""));
    assertThatIllegalArgumentException().isThrownBy(() -> new SandboxRegistrationGuard("short"));
  }
}
