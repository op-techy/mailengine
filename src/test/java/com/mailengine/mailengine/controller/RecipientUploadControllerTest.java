package com.mailengine.mailengine.controller;

import com.mailengine.mailengine.entity.FileUpload;
import com.mailengine.mailengine.entity.RecipientList;
import com.mailengine.mailengine.entity.enums.Role;
import com.mailengine.mailengine.entity.enums.UploadStatus;
import com.mailengine.mailengine.repository.FileUploadRepository;
import com.mailengine.mailengine.repository.RecipientListRepository;
import com.mailengine.mailengine.repository.UserRepository;
import com.mailengine.mailengine.security.JwtService;
import com.mailengine.mailengine.security.SecurityConfig;
import com.mailengine.mailengine.service.FileUploadService;
import com.mailengine.mailengine.service.RecipientService;
import com.mailengine.mailengine.support.TestUsers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

@WebMvcTest(RecipientController.class)
@Import({SecurityConfig.class, JwtService.class})
@TestPropertySource(properties = {"jwt.secret=" + TestUsers.SECRET, "jwt.expiration=3600000"})
class RecipientUploadControllerTest {

    @Autowired MockMvc mvc;

    @MockitoBean UserRepository userRepository;
    @MockitoBean RecipientService recipientService;
    @MockitoBean FileUploadService fileUploadService;
    @MockitoBean FileUploadRepository fileUploadRepository;
    @MockitoBean RecipientListRepository recipientListRepository;

    private final MockMultipartFile csv = new MockMultipartFile(
            "file", "list.csv", "text/csv", "email,first_name,last_name\na@x.com,A,B\n".getBytes());

    @BeforeEach
    void setUp() {
        RecipientList list = new RecipientList();
        list.setId(5L);
        when(recipientListRepository.findById(5L)).thenReturn(Optional.of(list));
        when(fileUploadRepository.save(any(FileUpload.class))).thenAnswer(i -> {
            FileUpload u = i.getArgument(0);
            if (u.getId() == null) u.setId(77L);
            return u;
        });
    }

    @Test
    void uploadIsAcceptedAndHandedToTheImportPool() throws Exception {
        MvcResult result = upload();

        assertThat(result.getResponse().getStatus()).isEqualTo(202);
        verify(fileUploadService).processImport(anyLong(), any(byte[].class), anyString(), anyLong());
    }

    @Test
    void fullImportQueueAnswers503AndMarksTheUploadFailed() throws Exception {
        doThrow(new TaskRejectedException("queue full"))
                .when(fileUploadService).processImport(anyLong(), any(byte[].class), anyString(), anyLong());

        MvcResult result = upload();

        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        assertThat(result.getResponse().getContentAsString()).contains("Too many imports", "\"uploadId\":77");
        ArgumentCaptor<FileUpload> saved = ArgumentCaptor.forClass(FileUpload.class);
        verify(fileUploadRepository, atLeastOnce()).save(saved.capture());
        assertThat(saved.getValue().getStatus())
                .as("a refused upload must not be left 'processing'")
                .isEqualTo(UploadStatus.failed);
    }

    private MvcResult upload() throws Exception {
        var editor = TestUsers.user(2L, Role.editor);
        return mvc.perform(multipart("/api/recipient-lists/{id}/upload", 5L).file(csv)
                        .with(authentication(new UsernamePasswordAuthenticationToken(editor, null, editor.getAuthorities()))))
                .andReturn();
    }
}
