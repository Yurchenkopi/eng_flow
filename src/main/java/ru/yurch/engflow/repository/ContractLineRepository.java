package ru.yurch.engflow.repository;

import java.util.List;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.yurch.engflow.model.ContractLine;

public interface ContractLineRepository extends JpaRepository<ContractLine, Long> {

    @EntityGraph(attributePaths = {"contract.customer", "project"})
    List<ContractLine> findAllByOrderByIdAsc();

    @EntityGraph(attributePaths = {"contract.customer", "project"})
    List<ContractLine> findByIdIn(java.util.Collection<Long> ids);

    @EntityGraph(attributePaths = {"contract.customer", "project"})
    List<ContractLine> findByProjectIdOrderByContractContractDateDescIdDesc(Long projectId);

    @EntityGraph(attributePaths = {"contract.customer", "project"})
    List<ContractLine> findByContractIdOrderByProjectDesignationAsc(Long contractId);
}
