package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.request.CreateRecipientRequest;
import com.mailengine.mailengine.dto.response.RecipientResponse;
import com.mailengine.mailengine.entity.*;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.exception.ResourceNotFoundException;
import com.mailengine.mailengine.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.context.SecurityContextHolder;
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
    private final SuppressionListRepository suppressionListRepository;

    @Transactional(readOnly = true)
    public Page<RecipientResponse> getRecipients(Long listId, String search, Pageable pageable) {
        findOrThrow(listId);
        if (StringUtils.hasText(search)) {
            return recipientRepository.searchByRecipientListId(listId, search, pageable)
                    .map(this::toResponse);
        }
        return recipientRepository.findByRecipientListId(listId, pageable).map(this::toResponse);
    }

    public RecipientResponse addRecipient(Long listId, CreateRecipientRequest request) {
        if (suppressionListRepository.existsByEmail(request.getEmail())) {
            throw new BadRequestException("This email address is suppressed and cannot be added");
        }

        Recipient recipient = recipientRepository.findByEmail(request.getEmail())
                .orElseGet(() -> {
                    Recipient r = new Recipient();
                    r.setEmail(request.getEmail());
                    r.setStatus(RecipientStatus.active);
                    return r;
                });

        if (recipient.getStatus() == RecipientStatus.unsubscribed ||
                recipient.getStatus() == RecipientStatus.bounced) {
            throw new BadRequestException("Recipient has unsubscribed or bounced and cannot be added");
        }

        recipient.setFirstName(request.getFirstName());
        recipient.setLastName(request.getLastName());
        recipient.setCompany(request.getCompany());
        recipientRepository.save(recipient);

        RecipientList list = findOrThrow(listId);
        if (!recipientListMemberRepository.existsByRecipientListIdAndRecipientId(
                listId, recipient.getId())) {
            RecipientListMemberId memberId = new RecipientListMemberId();
            memberId.setRecipientListId(listId);
            memberId.setRecipientId(recipient.getId());
            RecipientListMember member = new RecipientListMember();
            member.setId(memberId);
            member.setRecipientList(list);
            member.setRecipient(recipient);
            recipientListMemberRepository.save(member);
            list.setRecipientCount(list.getRecipientCount() + 1);
            recipientListRepository.save(list);
        }
        return toResponse(recipient);
    }

    public void unsubscribe(String email) {
        recipientRepository.findByEmail(email).ifPresent(r -> {
            r.setStatus(RecipientStatus.unsubscribed);
            recipientRepository.save(r);
        });

        if (!suppressionListRepository.existsByEmail(email)) {
            SuppressionList entry = new SuppressionList();
            entry.setEmail(email.toLowerCase());
            entry.setReason("unsubscribed");
            suppressionListRepository.save(entry);
        }
    }

    private RecipientList findOrThrow(Long listId) {
        return recipientListRepository.findById(listId)
                .orElseThrow(() -> new ResourceNotFoundException("Recipient list not found"));
    }

    private User getCurrentUser() {
        return (User) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }

    private RecipientResponse toResponse(Recipient r) {
        return new RecipientResponse(
                r.getId(), r.getEmail(), r.getFirstName(),
                r.getLastName(), r.getCompany(), r.getStatus(), r.getCreatedAt());
    }
}