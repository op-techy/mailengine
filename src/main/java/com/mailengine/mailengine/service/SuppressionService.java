package com.mailengine.mailengine.service;

import com.mailengine.mailengine.entity.Recipient;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.repository.RecipientRepository;
import com.mailengine.mailengine.repository.SuppressionListRepository;
import com.mailengine.mailengine.util.EmailAddresses;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The one place that decides an address must not be mailed again, and that answers whether it may be.
 *
 * <p>Unsubscribes (the email link, one-click, the API), permanent bounces and complaints all end here, so each
 * of them both changes the recipient's status and puts the address on the suppression list.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SuppressionService {

    private final SuppressionListRepository suppressionListRepository;
    private final RecipientRepository recipientRepository;

    @Transactional(readOnly = true)
    public boolean isSuppressed(String email) {
        String address = EmailAddresses.normalize(email);
        return !address.isEmpty() && suppressionListRepository.existsByEmail(address);
    }

    /** Adds the address to the suppression list; does nothing if it is already there (even from a concurrent insert). */
    @Transactional
    public void suppress(String email, String reason) {
        String address = EmailAddresses.normalize(email);
        if (!address.isEmpty()) suppressionListRepository.insertIfAbsent(address, reason);
    }

    /**
     * Stops all mail to an address: the recipient (if any, and only if still active, so a bounce is not turned
     * into an unsubscribe) gets {@code status}, and the address joins the suppression list.
     */
    @Transactional
    public void optOut(Recipient recipient, String email, RecipientStatus status, String reason) {
        if (recipient != null && recipient.getStatus() == RecipientStatus.active) {
            recipient.setStatus(status);
            recipientRepository.save(recipient);
        }
        suppress(email, reason);
        log.info("Stopped mailing {} ({})", EmailAddresses.normalize(email), reason);
    }
}
