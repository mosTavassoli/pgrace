package io.github.mostavassoli.pgrace.springexample;

import org.springframework.data.jpa.repository.JpaRepository;

interface ReservationRepository extends JpaRepository<Reservation, Long> {}
