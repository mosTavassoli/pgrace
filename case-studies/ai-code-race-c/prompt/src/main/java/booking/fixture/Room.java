package booking.fixture;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "room")
public class Room {
    @Id
    private Long id;

    protected Room() {}

    public Long getId() {
        return id;
    }
}
