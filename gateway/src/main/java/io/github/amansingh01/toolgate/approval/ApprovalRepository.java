package io.github.amansingh01.toolgate.approval;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ApprovalRepository extends JpaRepository<ApprovalRequest, Long> {

    Optional<ApprovalRequest> findFirstByAgentSessionAndUpstreamAndToolNameAndArgumentsHashAndStatusInOrderByIdDesc(
            String agentSession, String upstream, String toolName, String argumentsHash,
            Collection<ApprovalStatus> statuses);

    List<ApprovalRequest> findByStatusOrderByIdDesc(ApprovalStatus status);

    List<ApprovalRequest> findTop200ByOrderByIdDesc();

    List<ApprovalRequest> findByAgentSessionOrderByIdDesc(String agentSession);
}
