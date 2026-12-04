package com.mailengine.mailengine.service;

import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.repository.CampaignRepository;
import com.mailengine.mailengine.repository.TemplateRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Template images go to a public bucket: only real images, typed by the server. */
@ExtendWith(MockitoExtension.class)
class TemplateImageUploadTest {

    @Mock TemplateRepository templateRepository;
    @Mock CampaignRepository campaignRepository;
    @Mock S3Service s3Service;
    @InjectMocks TemplateService templateService;

    @Test
    void svgIsRefusedAndNothingIsStored() {
        MockMultipartFile svg = new MockMultipartFile("file", "logo.svg", "image/svg+xml",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> templateService.uploadImage(svg)).isInstanceOf(BadRequestException.class);
        verify(s3Service, never()).uploadBytes(any(), anyString(), anyString(), anyString());
    }

    @Test
    void htmlLabelledAsAnImageIsRefused() {
        MockMultipartFile html = new MockMultipartFile("file", "photo.png", "image/png",
                "<!DOCTYPE html><html><body>phish</body></html>".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> templateService.uploadImage(html)).isInstanceOf(BadRequestException.class);
        verify(s3Service, never()).uploadBytes(any(), anyString(), anyString(), anyString());
    }

    @Test
    void emptyFileIsRefused() {
        assertThatThrownBy(() -> templateService.uploadImage(new MockMultipartFile("file", new byte[0])))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void realImageIsStoredWithTheTypeItReallyIsWhateverTheClientSaid() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D};
        when(s3Service.uploadBytes(any(), anyString(), anyString(), anyString())).thenReturn("https://bucket/x.png");

        String url = templateService.uploadImage(new MockMultipartFile("file", "x.html", "text/html", png));

        assertThat(url).isEqualTo("https://bucket/x.png");
        verify(s3Service).uploadBytes(png, "image/png", ".png", "templates/images");
    }
}
