package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.StoredImage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface StoredImageRepository extends JpaRepository<StoredImage, Long> {

    Optional<StoredImage> findByIdAndDeletedAtIsNull(Long id);

    Optional<StoredImage> findByIdAndCompanyIdAndDeletedAtIsNull(Long id, Long companyId);

    Optional<StoredImage> findFirstByCompanyIdAndPublicUrlAndDeletedAtIsNull(Long companyId, String publicUrl);

    Optional<StoredImage> findFirstByPublicUrlAndSharedTrueAndDeletedAtIsNull(String publicUrl);

    List<StoredImage> findAllByCompanyIdAndPublicUrlInAndDeletedAtIsNull(Long companyId, Collection<String> publicUrls);

    List<StoredImage> findAllByPublicUrlInAndDeletedAtIsNull(Collection<String> publicUrls);

    @Query("select coalesce(sum(i.sizeBytes), 0) from StoredImage i where i.deletedAt is null")
    long sumActiveBytesGlobal();

    @Query("select coalesce(sum(i.sizeBytes), 0) from StoredImage i where i.companyId = :companyId and i.deletedAt is null")
    long sumActiveBytesByCompany(@Param("companyId") Long companyId);

    long countByCompanyIdAndDeletedAtIsNull(Long companyId);
}
