package ru.yurch.engflow.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import ru.yurch.engflow.model.Contract;

public interface ContractRepository extends JpaRepository<Contract, Long> {

    @Query("""
            select c from Contract c join fetch c.customer o where o.archivedAt is null and not exists
            (select l.id from ContractLine l where l.contract=c and l.project.id=:project)
            and exists (select l.id from ContractLine l where l.contract=c
                and l.status in (ru.yurch.engflow.model.ContractStatus.DRAFT, ru.yurch.engflow.model.ContractStatus.ACTIVE))
            order by c.contractDate desc,c.id desc
            """)
    List<Contract> candidates(Long project);
}
