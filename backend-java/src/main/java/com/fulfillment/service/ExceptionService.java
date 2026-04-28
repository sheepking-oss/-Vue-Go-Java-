package com.fulfillment.service;

import com.fulfillment.entity.OrderException;
import com.fulfillment.enums.ExceptionType;
import com.fulfillment.repository.OrderExceptionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class ExceptionService {

    private final OrderExceptionRepository exceptionRepository;
    private final RabbitTemplate rabbitTemplate;

    @Transactional
    public OrderException createException(String orderNo, ExceptionType type, String description, String detail) {
        String exceptionNo = generateExceptionNo();
        log.info("创建异常单: {}, 订单: {}, 类型: {}", exceptionNo, orderNo, type.getCode());

        OrderException exception = new OrderException();
        exception.setExceptionNo(exceptionNo);
        exception.setOrderNo(orderNo);
        exception.setType(type.getCode());
        exception.setStatus("PENDING");
        exception.setSeverity(type.getDefaultSeverity());
        exception.setDescription(description);
        exception.setDetail(detail);

        OrderException saved = exceptionRepository.save(exception);

        try {
            rabbitTemplate.convertAndSend("exception.exchange", "exception.created", saved);
        } catch (Exception e) {
            log.error("发送异常消息失败", e);
        }

        return saved;
    }

    @Transactional
    public void handleException(Long exceptionId, String handler, String handleRemark) {
        OrderException exception = exceptionRepository.findById(exceptionId)
            .orElseThrow(() -> new RuntimeException("异常单不存在: " + exceptionId));

        if (!exception.getStatus().equals("PENDING") && !exception.getStatus().equals("PROCESSING")) {
            throw new RuntimeException("异常单状态不允许处理: " + exception.getStatus());
        }

        exception.setStatus("RESOLVED");
        exception.setHandler(handler);
        exception.setHandleRemark(handleRemark);
        exception.setHandleTime(LocalDateTime.now());

        exceptionRepository.save(exception);
        log.info("异常单处理完成: {}", exception.getExceptionNo());
    }

    @Transactional
    public void escalateException(Long exceptionId) {
        OrderException exception = exceptionRepository.findById(exceptionId)
            .orElseThrow(() -> new RuntimeException("异常单不存在: " + exceptionId));

        if (!exception.getStatus().equals("PENDING")) {
            throw new RuntimeException("异常单状态不允许升级: " + exception.getStatus());
        }

        exception.setStatus("ESCALATED");
        exception.setSeverity("CRITICAL");

        exceptionRepository.save(exception);
        log.warn("异常单已升级: {}", exception.getExceptionNo());
    }

    public OrderException getExceptionById(Long id) {
        return exceptionRepository.findById(id).orElse(null);
    }

    public OrderException getExceptionByNo(String exceptionNo) {
        return exceptionRepository.findByExceptionNo(exceptionNo).orElse(null);
    }

    public List<OrderException> getExceptionsByOrderNo(String orderNo) {
        return exceptionRepository.findByOrderNo(orderNo);
    }

    public Page<OrderException> getExceptionList(int pageNum, int pageSize, String status, String type) {
        Pageable pageable = PageRequest.of(pageNum - 1, pageSize, Sort.by("createTime").descending());
        
        if (status != null && !status.isEmpty()) {
            return exceptionRepository.findByStatus(status, pageable);
        } else if (type != null && !type.isEmpty()) {
            return exceptionRepository.findByType(type, pageable);
        }
        
        return exceptionRepository.findAll(pageable);
    }

    public long countPendingExceptions() {
        return exceptionRepository.countByStatus("PENDING");
    }

    public long countTodayExceptions() {
        LocalDateTime startOfDay = LocalDateTime.now().withHour(0).withMinute(0).withSecond(0);
        LocalDateTime endOfDay = LocalDateTime.now().withHour(23).withMinute(59).withSecond(59);
        return exceptionRepository.countByCreateTimeBetween(startOfDay, endOfDay);
    }

    private String generateExceptionNo() {
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
        String timestamp = LocalDateTime.now().format(formatter);
        String random = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        return "EXP" + timestamp + random.toUpperCase();
    }
}
