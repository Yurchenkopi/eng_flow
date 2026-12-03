package ru.yurch.engflow.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.yurch.engflow.model.MaterialTransfer;

public interface MaterialTransferRepository extends JpaRepository<MaterialTransfer, Long> {

    @EntityGraph(
            attributePaths = {
                    "project",
                    "recipientOrganization",
                    "items",
                    "items.projectItem",
                    "items.projectItem.catalogItem",
                    "items.projectItem.catalogItem.measurementUnit"})
    List<MaterialTransfer> findByProjectIdOrderByTransferDateDescIdDesc(Long projectId);

    @Override
    @EntityGraph(
            attributePaths = {
                    "project",
                    "recipientOrganization",
                    "items",
                    "items.projectItem",
                    "items.projectItem.catalogItem",
                    "items.projectItem.catalogItem.measurementUnit"})
    Optional<MaterialTransfer> findById(Long id);
}
