package ru.yurch.engflow.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.yurch.engflow.model.TransferAct;

public interface TransferActRepository extends JpaRepository<TransferAct, Long> {

    @EntityGraph(attributePaths = {"contractLine.contract", "project"})
    List<TransferAct> findByContractLine_IdInOrderByActDateDescIdDesc(java.util.Set<Long> ids);

    @EntityGraph(
            attributePaths = {
                    "contractLine.contract",
                    "project",
                    "manufacturerOrganization",
                    "items",
                    "items.projectItemAllocation",
                    "items.projectItemAllocation.projectItem",
                    "items.projectItemAllocation.projectItem.catalogItem",
                    "items.projectItemAllocation.projectItem.catalogItem.measurementUnit",
                    "items.projectItemAllocation.projectAssembly",
                    "items.projectItemAllocation.projectSubsection",
                    "items.laserCuttingItem",
                    "items.laserCuttingItem.laserCuttingOrder"})
    List<TransferAct> findAllByOrderByYearDescNumberDesc();

    @EntityGraph(
            attributePaths = {
                    "contractLine.contract",
                    "project",
                    "manufacturerOrganization",
                    "items",
                    "items.projectItemAllocation",
                    "items.projectItemAllocation.projectItem",
                    "items.projectItemAllocation.projectItem.catalogItem",
                    "items.projectItemAllocation.projectItem.catalogItem.measurementUnit",
                    "items.projectItemAllocation.projectAssembly",
                    "items.projectItemAllocation.projectSubsection",
                    "items.laserCuttingItem",
                    "items.laserCuttingItem.laserCuttingOrder"})
    List<TransferAct> findByProjectIdOrderByYearDescNumberDesc(Long projectId);

    @Override
    @EntityGraph(
            attributePaths = {
                    "contractLine.contract",
                    "project",
                    "manufacturerOrganization",
                    "items",
                    "items.projectItemAllocation",
                    "items.projectItemAllocation.projectItem",
                    "items.projectItemAllocation.projectItem.catalogItem",
                    "items.projectItemAllocation.projectItem.catalogItem.measurementUnit",
                    "items.projectItemAllocation.projectAssembly",
                    "items.projectItemAllocation.projectSubsection",
                    "items.laserCuttingItem",
                    "items.laserCuttingItem.laserCuttingOrder"})
    Optional<TransferAct> findById(Long id);
}
