package io.github.mostavassoli.pgrace.springexample;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface ItemRepository extends JpaRepository<Item, Integer> {
    @Modifying
    @Query("update Item i set i.stock = i.stock - 1 where i.id = :id and i.stock > 0")
    int takeOneIfAvailable(@Param("id") int id);
}
