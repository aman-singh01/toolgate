package io.github.amansingh01.toolgate.secrets;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StoredSecretRepository extends JpaRepository<StoredSecret, Long> {

    Optional<StoredSecret> findByName(String name);

    boolean existsByName(String name);

    boolean existsByDecoy(String decoy);

    List<StoredSecret> findAllByOrderByName();
}
