package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.LoginIpAttempt;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface LoginIpAttemptRepository extends JpaRepository<LoginIpAttempt, Long> {

    Optional<LoginIpAttempt> findByIpAddress(String ipAddress);
}
