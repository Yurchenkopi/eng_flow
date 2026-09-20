# EngFlow

EngFlow — внутреннее веб-приложение для инженерной работы. Текущая версия позволяет вести организации и их контакты, проекты установок, общий каталог покупных изделий, разделы и комплектацию проекта, оформлять акты передачи позиций комплектации в цех, а также вести закупки проекта, запросы поставщикам и счета.

Согласованные требования находятся в [`docs/requirements.md`](docs/requirements.md), текущая модель предметной области — в [`docs/domain-model.md`](docs/domain-model.md).

## Стек

- Java 21
- Spring Boot 4.1.1
- Spring MVC, Spring Data JPA, Thymeleaf и Bean Validation
- PostgreSQL
- Liquibase с YAML changelog'ами
- Bootstrap 5
- Maven

## Требования для локального запуска

- JDK 21
- Maven 3.6.3 или новее
- PostgreSQL с доступной базой `eng_flow`

## Настройка PostgreSQL

Создайте базу и отдельного локального пользователя любым удобным административным способом. Например, из `psql` под администратором PostgreSQL:

```sql
CREATE USER eng_flow_app WITH PASSWORD 'replace_with_local_password';
CREATE DATABASE eng_flow OWNER eng_flow_app;
```

Пароль из примера замените локальным и не добавляйте его в Git. Таблицы автоматически создаются Liquibase при первом запуске. Hibernate работает в режиме `validate` и не создает схему самостоятельно.

Корневой changelog: `src/main/resources/db/changelog/db.changelog-master.yaml`.

## Переменные окружения

| Переменная | Значение по умолчанию | Назначение |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/eng_flow` | JDBC URL PostgreSQL |
| `DB_USERNAME` | `postgres` | Пользователь БД |
| `DB_PASSWORD` | пустая строка | Пароль БД |
| `SERVER_PORT` | `8080` | HTTP-порт приложения |
| `ENGFLOW_STORAGE_ROOT` | `./data` | Корневой каталог управляемого файлового хранилища; приложению нужны права чтения и записи |
| `INVOICE_STORAGE` | `./data/invoices` | Только совместимость со старыми файлами счетов, сохраненными до перехода на общее хранилище |

Пример для PowerShell в текущей сессии:

```powershell
$env:DB_USERNAME = 'eng_flow_app'
$env:DB_PASSWORD = 'replace_with_local_password'
$env:ENGFLOW_STORAGE_ROOT = 'C:\EngFlowData'
mvn spring-boot:run
```

В БД сохраняются только относительные ключи файлов. Для Linux/Orange Pi задайте, например,
`ENGFLOW_STORAGE_ROOT=/var/lib/engflow`; каталог должен существовать либо быть доступен приложению для создания.
Файлы счетов организуются внутри общего корня по году и поставщику. Перенос приложения требует совместного резервного
копирования PostgreSQL и каталога хранилища. При необходимости администратор может отдельно предоставить этот каталог
в локальной сети через Samba; приложение от сетевого протокола не зависит.

Старые значения `file_storage_name`, содержащие одно имя файла, продолжают читаться из `INVOICE_STORAGE`. Liquibase не
перемещает и не удаляет физические файлы автоматически. Новые загрузки получают относительный ключ внутри
`ENGFLOW_STORAGE_ROOT`.

## Команды

Запуск приложения:

```shell
mvn spring-boot:run
```

Тесты:

```shell
mvn test
```

Сборка исполняемого JAR:

```shell
mvn package
```

После запуска приложение доступно по адресу [http://localhost:8080](http://localhost:8080).
