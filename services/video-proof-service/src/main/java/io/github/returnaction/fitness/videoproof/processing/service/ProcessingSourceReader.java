package io.github.returnaction.fitness.videoproof.processing.service;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureManifest;
import io.github.returnaction.fitness.videoproof.capture.dto.FinishCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.capture.service.CaptureManifestValidator;
import io.github.returnaction.fitness.videoproof.processing.repository.ProcessingSourceRepository;
import io.github.returnaction.fitness.videoproof.processing.repository.projection.ProcessingPartRow;
import io.github.returnaction.fitness.videoproof.processing.repository.projection.ProcessingSubmissionRow;
import io.github.returnaction.fitness.videoproof.upload.configuration.S3Properties;
import io.github.returnaction.fitness.videoproof.upload.storage.S3UploadSigner;
import jakarta.validation.Validator;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Сверяет манифест и версии до первого обращения к S3. Подпись устройства проверена при SEALED. */
@Service
@RequiredArgsConstructor
public class ProcessingSourceReader {
    private final ProcessingSourceRepository processingSourceRepo;
    private final CaptureManifestValidator captureManifestValidator;
    private final S3Properties s3Properties;
    private final ObjectMapper objectMapper;
    private final Validator validator;

    /** Возвращает комплект в порядке init, 0, 1, … либо останавливает сборку при расхождении. */
    @Transactional(readOnly = true)
    public ProcessingSource read(UUID jobId) {
        ProcessingSubmissionRow submission = processingSourceRepo.submission(jobId)
            .orElseThrow(ProcessingSourceReader::integrityFailure);
        CaptureManifest manifest = manifest(submission);
        UUID submissionId = submission.getSubmissionId();
        List<ProcessingPartRow> rows = processingSourceRepo.parts(submission.getAttemptId(), submissionId,
            s3Properties.bucket());
        List<ProcessingSource.Part> parts = new ArrayList<>(rows.size());
        for (ProcessingPartRow row : rows) {
            if (!row.isConfirmed()
                || !S3UploadSigner.objectKey(submissionId, row.getPartNumber()).equals(row.getObjectKey())) {
                throw integrityFailure();
            }
            parts.add(new ProcessingSource.Part(row.getObjectKey(), row.getObjectVersion(), row.getSizeBytes(),
                row.getSha256()));
        }
        try {
            captureManifestValidator.validateParts(manifest, rows, submission.getMaxDurationSeconds());
        } catch (CaptureException mismatch) {
            throw integrityFailure();
        }
        return new ProcessingSource(submissionId, manifest.totalDurationMs(), parts);
    }

    /** Проверяет структуру сохранённых байтов и привязку к исходной попытке. */
    private CaptureManifest manifest(ProcessingSubmissionRow submission) {
        FinishCaptureRequest request;
        try {
            request = objectMapper.readValue(submission.getSignedManifest(), FinishCaptureRequest.class);
        } catch (JacksonException invalid) {
            throw integrityFailure();
        }
        if (request == null || !validator.validate(request).isEmpty()
            || !submission.getAttemptId().equals(request.manifest().attemptId())
            || !submission.getDeviceId().equals(request.manifest().deviceId())) {
            throw integrityFailure();
        }
        return request.manifest();
    }

    /** Исключение не содержит байтов записи или поля манифеста. */
    private static ProcessingFailure integrityFailure() {
        return new ProcessingFailure(ProcessingError.INTEGRITY_FAILED);
    }
}
