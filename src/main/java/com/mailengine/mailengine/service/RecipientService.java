package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.request.CreateRecipientRequest;
import com.mailengine.mailengine.dto.response.RecipientResponse;
import com.mailengine.mailengine.entity.*;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.exception.ResourceNotFoundException;
import com.mailengine.mailengine.repository.*;
import com.mailengine.mailengine.util.EmailAddresses;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
@Transactional
public class RecipientService {

    private final RecipientRepository recipientRepository;
    private final RecipientListRepository recipientListRepository;
    private final RecipientListMemberRepository recipientListMemberRepository;
    private final SuppressionService suppressionService;

    @Transactional(readOnly = true)
    public Page<RecipientResponse> getRecipients(Long listId, String search, Pageable pageable) {
        findOrThrow(listId);
        if (StringUtils.hasText(search)) {
            return recipientRepository.searchByRecipientListId(listId, search, pageable)
                    .map(this::toResponse);
        }
        return recipientRepository.findByRecipientListId(listId, pageable).map(this::toResponse);
    }

    /**
     * Adds one recipient to a list. The address is normalised like imports, so "Foo@X.com" can't slip past an
     * opt-out recorded for "foo@x.com".
     */
    public RecipientResponse addRecipient(Long listId, CreateRecipientRequest request) {
        String email = EmailAddresses.normalize(request.getEmail());
        if (suppressionService.isSuppressed(email)) {
            throw new BadRequestException("This email address is suppressed and cannot be added");
        }

        Recipient recipient = recipientRepository.findByEmail(email)
                .orElseGet(() -> {
                    Recipient r = new Recipient();
                    r.setEmail(email);
                    r.setStatus(RecipientStatus.active);
                    return r;
                });

        if (recipient.getStatus() != RecipientStatus.active) {
            throw new BadRequestException("Recipient has unsubscribed, bounced or complained and cannot be added");
        }

        recipient.setFirstName(request.getFirstName());
        recipient.setLastName(request.getLastName());
        recipient.setCompany(request.getCompany());
        recipientRepository.save(recipient);

        RecipientList list = findOrThrow(listId);
        if (!recipientListMemberRepository.existsByRecipientListIdAndRecipientId(listId, recipient.getId())) {
            addMemberToList(list, recipient);
            list.setRecipientCount(list.getRecipientCount() + 1);
            recipientListRepository.save(list);
        }
        return toResponse(recipient);
    }

    public void unsubscribe(String email) {
        String address = EmailAddresses.normalize(email);
        Recipient recipient = recipientRepository.findByEmail(address).orElse(null);
        suppressionService.optOut(recipient, address, RecipientStatus.unsubscribed, "unsubscribed");
    }

    private RecipientList findOrThrow(Long listId) {
        return recipientListRepository.findById(listId)
                .orElseThrow(() -> new ResourceNotFoundException("Recipient list not found"));
    }

    private void addMemberToList(RecipientList list, Recipient recipient) {
        RecipientListMemberId memberId = new RecipientListMemberId();
        memberId.setRecipientListId(list.getId());
        memberId.setRecipientId(recipient.getId());

        RecipientListMember member = new RecipientListMember();
        member.setId(memberId);
        member.setRecipientList(list);
        member.setRecipient(recipient);

        recipientListMemberRepository.save(member);
    }

    private RecipientResponse toResponse(Recipient r) {
        return new RecipientResponse(
                r.getId(), r.getEmail(), r.getFirstName(),
                r.getLastName(), r.getCompany(), r.getStatus(), r.getCreatedAt());
    }
}