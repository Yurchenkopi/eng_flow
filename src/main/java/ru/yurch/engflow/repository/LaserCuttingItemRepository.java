package ru.yurch.engflow.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.yurch.engflow.model.LaserCuttingItem;

public interface LaserCuttingItemRepository extends JpaRepository<LaserCuttingItem, Long> {

    @EntityGraph(attributePaths = {"laserCuttingOrder", "laserCuttingOrder.project"})
    List<LaserCuttingItem> findByLaserCuttingOrderProjectIdOrderByIdAsc(Long projectId);

    @EntityGraph(attributePaths = {"laserCuttingOrder", "laserCuttingOrder.project"})
    Optional<LaserCuttingItem> findByIdAndLaserCuttingOrderProjectId(Long id, Long projectId);
}
