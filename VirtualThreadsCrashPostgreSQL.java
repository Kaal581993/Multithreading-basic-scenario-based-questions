/**
* Switching from a 50-thread Tomcat pool to
* Executors.newVirtualThreadPerTaskExecutor() handles 10,000
* simultaneous requests inside the JVM — and immediately overwhelms
* PostgreSQL (max 100 connections). What’s missing?
*/
