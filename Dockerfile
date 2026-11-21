FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY src/main ./src/main
RUN mkdir out && javac -d out $(find src/main -name '*.java') && cp -r src/main/resources/* out/

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends bash && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /src/out ./out
RUN useradd -r nexo && mkdir data && chown nexo data
USER nexo
ENV DATA_FILE=/app/data/nexo.json PORT=3000
EXPOSE 3000
CMD ["java", "-cp", "out", "br.com.nexo.App"]
