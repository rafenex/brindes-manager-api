package br.com.rafael.brindesmanager.entity;

import jakarta.persistence.*;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "xbz_request_reservations")
@NoArgsConstructor
public class XbzRequestReservation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long companyId;

    @Column(nullable = false)
    private Instant reservedAt;

    public XbzRequestReservation(Long companyId, Instant reservedAt) {
        this.companyId = companyId;
        this.reservedAt = reservedAt;
    }
}
