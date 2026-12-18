package io.github.amansingh01.toolgate.audit;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface AuditEventRepository extends JpaRepository<AuditEvent, Long>, JpaSpecificationExecutor<AuditEvent> {

    long countByDecision(AuditDecision decision);

    long countByDecisionAndUpstreamAndToolName(AuditDecision decision, String upstream, String toolName);
}
