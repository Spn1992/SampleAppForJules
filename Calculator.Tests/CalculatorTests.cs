using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.AspNetCore.Mvc.Testing;

namespace Calculator.Tests;

public class CalculatorTests : IClassFixture<WebApplicationFactory<Program>>
{
    private readonly HttpClient _client;

    public CalculatorTests(WebApplicationFactory<Program> factory)
    {
        _client = factory.CreateClient();
    }

    [Theory]
    [InlineData(10, 5, "add", 15)]
    [InlineData(10, 5, "subtract", 5)]
    [InlineData(10, 5, "multiply", 50)]
    [InlineData(10, 5, "divide", 2)]
    [InlineData(5.5, 2.2, "add", 7.7)]
    [InlineData(85, null, "percentage", 0.85)]
    public async Task Calculate_ReturnsCorrectResult(double operand1, double? operand2, string op, double expectedResult)
    {
        // Arrange
        var request = new { Operand1 = operand1, Operand2 = operand2, Operator = op };

        // Act
        var response = await _client.PostAsJsonAsync("/api/calculator/calculate", request);

        // Assert
        response.EnsureSuccessStatusCode();
        var result = await response.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(expectedResult, result.GetProperty("result").GetDouble(), 5);
    }

    [Fact]
    public async Task Calculate_DivideByZero_ReturnsBadRequest()
    {
        // Arrange
        var request = new { Operand1 = 10, Operand2 = 0, Operator = "divide" };

        // Act
        var response = await _client.PostAsJsonAsync("/api/calculator/calculate", request);

        // Assert
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        var errorResult = await response.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal("Cannot divide by zero", errorResult.GetProperty("error").GetString());
    }

    [Fact]
    public async Task Calculate_InvalidOperator_ReturnsBadRequest()
    {
        // Arrange
        var request = new { Operand1 = 10, Operand2 = 5, Operator = "invalid" };

        // Act
        var response = await _client.PostAsJsonAsync("/api/calculator/calculate", request);

        // Assert
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        var errorResult = await response.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal("Invalid operator", errorResult.GetProperty("error").GetString());
    }
}
