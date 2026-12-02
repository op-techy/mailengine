package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.RecipientList;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface RecipientListRepository extends JpaRepository<RecipientList, Long> {

    /**
     * Sets recipient_count from the actual memberships, in one statement. Used after imports so the
     * count is right even when an import stops partway, runs alongside another import, or the
     * list was edited meanwhile (only this column is written).
     */
    @Transactional
    @Modifying
    @Query("""
            update RecipientList l
               set l.recipientCount = (select count(m) from RecipientListMember m where m.recipientList.id = :listId)
             where l.id = :listId""")
    int refreshRecipientCount(@Param("listId") Long listId);
}
