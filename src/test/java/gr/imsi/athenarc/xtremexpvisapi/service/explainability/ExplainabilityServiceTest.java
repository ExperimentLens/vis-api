package gr.imsi.athenarc.xtremexpvisapi.service.explainability;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.Status;
import org.junit.jupiter.api.Test;

class ExplainabilityServiceTest {

  @Test
  void retriesOnlyTheTransportErrorsThatPassOnASecondTry() {
    assertTrue(ExplainabilityService.isTransportFlake(
        Status.INTERNAL.withDescription("Received unexpected EOS on DATA frame from server").asRuntimeException()));
    assertTrue(ExplainabilityService.isTransportFlake(
        Status.UNKNOWN.withDescription("missing GRPC status in response").asRuntimeException()));

    assertFalse(ExplainabilityService.isTransportFlake(
        Status.UNKNOWN.withDescription("Exception calling application: KeyError('model')").asRuntimeException()));
    assertFalse(ExplainabilityService.isTransportFlake(Status.UNKNOWN.asRuntimeException()));
    assertFalse(ExplainabilityService.isTransportFlake(Status.INVALID_ARGUMENT.asRuntimeException()));
  }
}
