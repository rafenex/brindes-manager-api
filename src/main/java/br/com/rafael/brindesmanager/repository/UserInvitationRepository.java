package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.UserInvitation;
import br.com.rafael.brindesmanager.enums.InvitationStatus;
import br.com.rafael.brindesmanager.enums.UserRole;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface UserInvitationRepository extends JpaRepository<UserInvitation, Long> {

    @EntityGraph(attributePaths = "company")
    Optional<UserInvitation> findByTokenHash(String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from UserInvitation i join fetch i.company where i.tokenHash = :tokenHash")
    Optional<UserInvitation> findLockedByTokenHash(@Param("tokenHash") String tokenHash);

    @EntityGraph(attributePaths = "company")
    Optional<UserInvitation> findWithCompanyById(Long id);

    @EntityGraph(attributePaths = "company")
    List<UserInvitation> findAllByCompanyIdAndRoleOrderByCreatedAtDesc(Long companyId, UserRole role);

    @EntityGraph(attributePaths = "company")
    List<UserInvitation> findAllByRoleOrderByCreatedAtDesc(UserRole role);

    List<UserInvitation> findAllByEmailIgnoreCaseAndStatus(String email, InvitationStatus status);

    Optional<UserInvitation> findTopByEmailIgnoreCaseOrderByCreatedAtDesc(String email);

    long countByEmailIgnoreCaseAndCreatedAtAfter(String email, LocalDateTime since);

    long countByCompanyIdAndRoleAndStatusAndExpiresAtAfter(
            Long companyId, UserRole role, InvitationStatus status, LocalDateTime now);
}
