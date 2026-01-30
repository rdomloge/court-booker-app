# Court Booker Application

A Spring Boot application for managing court bookings.

## Technologies

- Java 17
- Spring Boot 3.2.1
- Spring Web
- Spring Data JPA
- H2 Database (in-memory)
- Maven

## Getting Started

### Prerequisites

- Java 17 or higher
- Maven 3.6+

### Running the Application

```bash
mvn spring-boot:run
```

The application will start on `http://localhost:8080`

### H2 Console

Access the H2 database console at: `http://localhost:8080/h2-console`

- JDBC URL: `jdbc:h2:mem:courtdb`
- Username: `sa`
- Password: (leave empty)

## Building the Application

```bash
mvn clean package
```

## Running Tests

```bash
mvn test
```
