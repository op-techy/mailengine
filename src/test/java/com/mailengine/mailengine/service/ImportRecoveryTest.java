package com.mailengine.mailengine.service;

import com.mailengine.mailengine.entity.enums.UploadStatus;
import com.mailengine.mailengine.repository.FileUploadRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ImportRecoveryTest {

    @Mock FileUploadRepository fileUploadRepository;
    @InjectMocks ImportRecovery recovery;

    @Test
    void uploadsLeftProcessingByThePreviousRunAreMarkedFailed() {
        when(fileUploadRepository.updateStatus(UploadStatus.processing, UploadStatus.failed)).thenReturn(3);

        assertThat(recovery.failInterruptedImports()).isEqualTo(3);
        verify(fileUploadRepository).updateStatus(UploadStatus.processing, UploadStatus.failed);
    }
}
