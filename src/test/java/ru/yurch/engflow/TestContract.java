package ru.yurch.engflow;

import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import ru.yurch.engflow.model.Contract;
import ru.yurch.engflow.model.ContractLine;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.model.Project;

public final class TestContract {

    private TestContract() {
    }

    public static ContractLine active(EntityManager em, Project project) {
        var rows = em
                .createQuery(
                        "select l from ContractLine l where l.project.id=:id and l.status=ru.yurch.engflow.model.ContractStatus.ACTIVE",
                        ContractLine.class)
                .setParameter("id", project.getId()).getResultList();
        if (!rows.isEmpty()) {
            return rows.getFirst();
        }
        var customer = new Organization();
        customer.setName("Customer " + project.getId());
        customer.getRoles().add(OrganizationRole.CUSTOMER);
        em.persist(customer);
        var actor = em.createQuery("select min(u.id) from AppUser u", Long.class).getSingleResult();
        var header = new Contract("Test-" + project.getId(), LocalDate.now(), customer, null, actor);
        em.persist(header);
        var row = new ContractLine(header, project, 1, LocalDate.now().plusDays(1));
        row.activate();
        em.persist(row);
        em.flush();
        return row;
    }
}
