package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.request.CreateRecipientRequest;
import com.mailengine.mailengine.entity.Recipient;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.repository.RecipientListMemberRepository;
import com.mailengine.mailengine.repository.RecipientListRepository;
import com.mailengine.mailengine.repository.RecipientRepository;
import com.mailengine.mailengine.repository.SuppressionListRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Opt-outs: one spelling of each address, and both the recipient status and the suppression list. */
@ExtendWith(MockitoExtension.class)
class SuppressionServiceTest {

    @Mock SuppressionListRepository suppressionListRepository;
    @Mock RecipientRepository recipientRepository;
    @Mock RecipientListRepository recipientListRepository;
    @Mock RecipientListMemberRepository memberRepository;
    SuppressionService suppression;

    @BeforeEach
    void setUp() {
        suppression = new SuppressionService(suppressionListRepository, recipientRepository);
    }

    @Test
    void addressesAreNormalisedBeforeLookupAndInsert() {
        when(suppressionListRepository.existsByEmail("ann@x.test")).thenReturn(true);

        assertThat(suppression.isSuppressed("  Ann@X.test ")).isTrue();
        suppression.suppress(" Ann@X.TEST", "unsubscribed");

        verify(suppressionListRepository).insertIfAbsent("ann@x.test", "unsubscribed");
    }

    @Test
    void blankAddressIsNeverSuppressed() {
        assertThat(suppression.isSuppressed(null)).isFalse();
        suppression.suppress("  ", "bounced");

        verifyNoInteractions(suppressionListRepository);
    }

    @Test
    void optOutChangesOnlyAnActiveRecipientsStatus() {
        Recipient active = recipient(RecipientStatus.active);
        Recipient bounced = recipient(RecipientStatus.bounced);

        suppression.optOut(active, "a@x.test", RecipientStatus.unsubscribed, "unsubscribed");
        suppression.optOut(bounced, "b@x.test", RecipientStatus.unsubscribed, "unsubscribed");

        assertThat(active.getStatus()).isEqualTo(RecipientStatus.unsubscribed);
        assertThat(bounced.getStatus()).as("a bounce stays a bounce").isEqualTo(RecipientStatus.bounced);
        verify(suppressionListRepository).insertIfAbsent("a@x.test", "unsubscribed");
        verify(suppressionListRepository).insertIfAbsent("b@x.test", "unsubscribed");
    }

    @Test
    void addingARecipientInAnotherCaseCannotBypassAnOptOut() {
        RecipientService recipients = new RecipientService(
                recipientRepository, recipientListRepository, memberRepository, suppression);
        when(suppressionListRepository.existsByEmail("foo@x.test")).thenReturn(true);
        CreateRecipientRequest request = new CreateRecipientRequest();
        ReflectionTestUtils.setField(request, "email", "Foo@X.test");

        assertThatThrownBy(() -> recipients.addRecipient(1L, request)).isInstanceOf(BadRequestException.class);
        verify(recipientRepository, never()).save(any());
    }

    @Test
    void complainedRecipientCannotBeAddedBack() {
        RecipientService recipients = new RecipientService(
                recipientRepository, recipientListRepository, memberRepository, suppression);
        when(recipientRepository.findByEmail("c@x.test")).thenReturn(Optional.of(recipient(RecipientStatus.complained)));
        CreateRecipientRequest request = new CreateRecipientRequest();
        ReflectionTestUtils.setField(request, "email", "c@x.test");

        assertThatThrownBy(() -> recipients.addRecipient(1L, request)).isInstanceOf(BadRequestException.class);
        verify(recipientRepository, never()).save(any());
    }

    private static Recipient recipient(RecipientStatus status) {
        Recipient r = new Recipient();
        r.setEmail("r@x.test");
        r.setStatus(status);
        return r;
    }
}
