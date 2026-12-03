package ru.yurch.engflow.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.yurch.engflow.model.MaterialTransferItem;

public interface MaterialTransferItemRepository extends JpaRepository<MaterialTransferItem, Long> {

    List<MaterialTransferItem> findByProjectItemId(Long projectItemId);
}
