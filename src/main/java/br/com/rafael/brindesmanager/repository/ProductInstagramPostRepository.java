package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.ProductInstagramPost;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ProductInstagramPostRepository extends JpaRepository<ProductInstagramPost, Long> {

    List<ProductInstagramPost> findAllByCompanyIdAndProductIdOrderByCreatedAtDescIdDesc(long companyId, long productId);

    Optional<ProductInstagramPost> findByIdAndCompanyIdAndProductId(long id, long companyId, long productId);
}
