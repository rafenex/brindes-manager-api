package br.com.rafael.brindesmanager.service;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class XbzRequestService {

    public record Result(XbzClient.Outcome outcome, XbzQuotaService.Quota quota) {}

    private final XbzQuotaService quota;
    private final XbzSettingsService settings;
    private final XbzClient client;

    public Result test(long companyId, long supplierId) {
        var reservation = reserve(companyId, supplierId);
        if (reservation.preparedRequest() == null) {
            return new Result(null, reservation.quota());
        }
        var outcome = client.test(reservation.preparedRequest());
        return new Result(outcome, quota.read(companyId));
    }

    public record CatalogResult(XbzClient.Outcome outcome, XbzCatalogReader.Catalog catalog, boolean invalid,
                                XbzQuotaService.Quota quota) {}

    public CatalogResult download(long companyId, long supplierId, XbzCatalogReader reader) {
        var reservation = reserve(companyId, supplierId);
        if (reservation.preparedRequest() == null) {
            return new CatalogResult(null, null, false, reservation.quota());
        }
        var download = client.download(reservation.preparedRequest(), reader);
        return new CatalogResult(download.outcome(), download.catalog(), download.invalid(), quota.read(companyId));
    }
    private XbzQuotaService.Reservation<XbzSettingsService.Credentials> reserve(long companyId, long supplierId) {
        try {
            return quota.reserve(companyId, () -> {
                var credentials = settings.prepare(companyId, supplierId);
                client.requireAvailable();
                return credentials;
            });
        } catch (DataAccessException | TransactionException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Não foi possível reservar a cota XBZ");
        }
    }
}
