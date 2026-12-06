package com.sachingupta.contactnexus.contact;

import com.sachingupta.contactnexus.common.NotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class JobsControllerTest {

    @Test
    void backfillIsNotFoundWithoutToken() {
        AiBackfillService backfill = mock(AiBackfillService.class);
        JobsController controller = new JobsController(mock(BirthdayService.class), backfill);
        ReflectionTestUtils.setField(controller, "token", "");

        assertThrows(NotFoundException.class, () -> controller.aiBackfill("x"));
        verifyNoInteractions(backfill);
    }
}
