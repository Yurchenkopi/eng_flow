package ru.yurch.engflow.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.yurch.engflow.model.LaserCuttingOrder;

public interface LaserCuttingOrderRepository extends JpaRepository<LaserCuttingOrder, Long> {

    @EntityGraph(attributePaths = {"project", "manufacturerOrganization", "items"})
    List<LaserCuttingOrder> findByProjectIdOrderByCreatedAtDesc(Long projectId);

    @Override
    @EntityGraph(attributePaths = {"project", "manufacturerOrganization", "items"})
    Optional<LaserCuttingOrder> findById(Long id);
}
