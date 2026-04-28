package com.fulfillment.service;

import com.fulfillment.entity.SagaStep;
import com.fulfillment.entity.SagaTransaction;
import com.fulfillment.enums.SagaStatus;
import com.fulfillment.enums.SagaStepStatus;
import com.fulfillment.enums.SagaType;
import com.fulfillment.repository.SagaTransactionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class SagaService {

    private final SagaTransactionRepository sagaTransactionRepository;

    @Value("${saga.timeout:300}")
    private int sagaTimeout;

    @Transactional
    public void beginSaga(String transactionId, SagaType sagaType, int totalSteps) {
        if (sagaTransactionRepository.existsByTransactionId(transactionId)) {
            log.warn("Saga事务已存在: {}", transactionId);
            return;
        }

        SagaTransaction saga = new SagaTransaction();
        saga.setTransactionId(transactionId);
        saga.setSagaType(sagaType.getCode());
        saga.setStatus(SagaStatus.STARTED.getCode());
        saga.setCurrentStep(0);
        saga.setTotalSteps(totalSteps);
        saga.setExpireTime(LocalDateTime.now().plusSeconds(sagaTimeout));

        sagaTransactionRepository.save(saga);
        log.info("Saga事务开始: {}, 类型: {}, 步骤数: {}", transactionId, sagaType.getCode(), totalSteps);
    }

    @Transactional
    public void executeStep(String transactionId, String stepName, 
                           String requestData, String context) {
        Optional<SagaTransaction> sagaOpt = sagaTransactionRepository.findByTransactionId(transactionId);
        if (sagaOpt.isEmpty()) {
            log.error("Saga事务不存在: {}", transactionId);
            return;
        }

        SagaTransaction saga = sagaOpt.get();
        
        if (!saga.getStatus().equals(SagaStatus.STARTED.getCode()) && 
            !saga.getStatus().equals(SagaStatus.PROCESSING.getCode())) {
            log.warn("Saga事务状态不允许执行步骤: {}, 当前状态: {}", transactionId, saga.getStatus());
            return;
        }

        saga.setStatus(SagaStatus.PROCESSING.getCode());
        saga.setCurrentStep(saga.getCurrentStep() + 1);
        saga.setContext(context);

        SagaStep step = new SagaStep();
        step.setStepOrder(saga.getCurrentStep());
        step.setStepName(stepName);
        step.setStatus(SagaStepStatus.SUCCEEDED.getCode());
        step.setRequestData(requestData);
        step.setExecuteTime(LocalDateTime.now());

        saga.addStep(step);
        sagaTransactionRepository.save(saga);

        log.info("Saga步骤执行成功: {}, 步骤: {}/{}", 
            transactionId, saga.getCurrentStep(), saga.getTotalSteps());
    }

    @Transactional
    public void failStep(String transactionId, String stepName, String errorMessage) {
        Optional<SagaTransaction> sagaOpt = sagaTransactionRepository.findByTransactionId(transactionId);
        if (sagaOpt.isEmpty()) {
            log.error("Saga事务不存在: {}", transactionId);
            return;
        }

        SagaTransaction saga = sagaOpt.get();
        saga.setStatus(SagaStatus.FAILED.getCode());
        saga.setErrorMessage(errorMessage);

        for (SagaStep step : saga.getSteps()) {
            if (step.getStepName().equals(stepName)) {
                step.setStatus(SagaStepStatus.FAILED.getCode());
                step.setErrorMessage(errorMessage);
                break;
            }
        }

        sagaTransactionRepository.save(saga);
        log.error("Saga步骤失败: {}, 步骤: {}, 错误: {}", transactionId, stepName, errorMessage);
    }

    @Transactional
    public void completeSaga(String transactionId) {
        Optional<SagaTransaction> sagaOpt = sagaTransactionRepository.findByTransactionId(transactionId);
        if (sagaOpt.isEmpty()) {
            log.error("Saga事务不存在: {}", transactionId);
            return;
        }

        SagaTransaction saga = sagaOpt.get();
        saga.setStatus(SagaStatus.COMPLETED.getCode());

        sagaTransactionRepository.save(saga);
        log.info("Saga事务完成: {}", transactionId);
    }

    @Transactional
    public void failSaga(String transactionId, String errorMessage) {
        Optional<SagaTransaction> sagaOpt = sagaTransactionRepository.findByTransactionId(transactionId);
        if (sagaOpt.isEmpty()) {
            log.error("Saga事务不存在: {}", transactionId);
            return;
        }

        SagaTransaction saga = sagaOpt.get();
        saga.setStatus(SagaStatus.FAILED.getCode());
        saga.setErrorMessage(errorMessage);

        sagaTransactionRepository.save(saga);
        log.error("Saga事务失败: {}, 错误: {}", transactionId, errorMessage);
    }

    @Transactional
    public void compensateSaga(String transactionId) {
        Optional<SagaTransaction> sagaOpt = sagaTransactionRepository.findByTransactionId(transactionId);
        if (sagaOpt.isEmpty()) {
            log.error("Saga事务不存在: {}", transactionId);
            return;
        }

        SagaTransaction saga = sagaOpt.get();
        
        if (!saga.getStatus().equals(SagaStatus.FAILED.getCode())) {
            log.warn("Saga事务状态不允许补偿: {}, 当前状态: {}", transactionId, saga.getStatus());
            return;
        }

        saga.setStatus(SagaStatus.COMPENSATING.getCode());
        sagaTransactionRepository.save(saga);

        List<SagaStep> steps = saga.getSteps();
        for (int i = steps.size() - 1; i >= 0; i--) {
            SagaStep step = steps.get(i);
            if (step.getStatus().equals(SagaStepStatus.SUCCEEDED.getCode())) {
                log.info("执行补偿: {}, 步骤: {}", transactionId, step.getStepName());
                
                step.setStatus(SagaStepStatus.COMPENSATING.getCode());
                step.setCompensationTime(LocalDateTime.now());
                
                compensateStep(saga, step);
                
                step.setStatus(SagaStepStatus.COMPENSATED.getCode());
            }
        }

        saga.setStatus(SagaStatus.COMPENSATED.getCode());
        sagaTransactionRepository.save(saga);

        log.info("Saga事务补偿完成: {}", transactionId);
    }

    private void compensateStep(SagaTransaction saga, SagaStep step) {
        log.info("补偿步骤: {}, 数据: {}", step.getStepName(), step.getRequestData());
    }

    @Scheduled(fixedRate = 60000)
    @Transactional
    public void processExpiredSagas() {
        LocalDateTime now = LocalDateTime.now();
        List<String> pendingStatuses = Arrays.asList(
            SagaStatus.STARTED.getCode(),
            SagaStatus.PROCESSING.getCode()
        );

        List<SagaTransaction> expiredSagas = sagaTransactionRepository.findExpiredTransactions(
            pendingStatuses, now
        );

        for (SagaTransaction saga : expiredSagas) {
            log.warn("检测到过期Saga事务: {}, 超时时间: {}", 
                saga.getTransactionId(), saga.getExpireTime());
            
            try {
                saga.setStatus(SagaStatus.FAILED.getCode());
                saga.setErrorMessage("Saga事务超时");
                sagaTransactionRepository.save(saga);
                
                compensateSaga(saga.getTransactionId());
            } catch (Exception e) {
                log.error("处理过期Saga事务失败: {}", saga.getTransactionId(), e);
            }
        }
    }

    public SagaTransaction getSagaByTransactionId(String transactionId) {
        return sagaTransactionRepository.findByTransactionId(transactionId).orElse(null);
    }

    public List<SagaTransaction> getFailedSagas() {
        return sagaTransactionRepository.findByStatus(SagaStatus.FAILED.getCode());
    }
}
