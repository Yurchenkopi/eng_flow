package ru.yurch.engflow.repository;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.yurch.engflow.model.AppUser;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {

    Optional<AppUser> findByUsername(String username);
}
